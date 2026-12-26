package com.githubsteward;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.github.*;
import com.githubsteward.jobs.WatchService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"steward.multi-user=true",
        "spring.datasource.url=jdbc:h2:mem:accounts;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountWorkflowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired WatchService watches;
    @Autowired JdbcTemplate db;
    @MockitoBean GitHubClient github;

    private JsonNode send(String url, String token, String body) throws Exception {
        var response = mvc.perform(post("/api/" + url).header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    private String register(String name) throws Exception {
        return "Bearer " + send("account/register", "", "{\"username\":\"" + name
                + "\",\"password\":\"synthetic12345\"}").get("token").asText();
    }

    private JsonNode await(long id, String token) throws Exception {
        long start = System.nanoTime();
        while (System.nanoTime()-start < TimeUnit.SECONDS.toNanos(10)) {
            var response = mvc.perform(get("/api/repositories/"+id+"/jobs").header("Authorization", token))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var result = json.readTree(response.getContentAsByteArray());
            if (!result.path("status").asText().equals("RUNNING")) return result;
            Thread.sleep(25);
        }
        throw new AssertionError("Analysis timed out");
    }

    @Test
    void loginRequiresThePasswordAndAnActiveUnexpiredAccount() throws Exception {
        String initial = register("AccountLifecycle");
        var body = "{\"username\":\"accountlifecycle\",\"password\":\"synthetic12345\"}";
        mvc.perform(post("/api/account/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/account/login").contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("12345","12346")))
                .andExpect(status().isUnauthorized());
        String token = "Bearer " + send("account/login","",body).get("token").asText();
        assertThat(token).isNotEqualTo(initial);
        mvc.perform(get("/api/account").header("Authorization",token))
                .andExpect(jsonPath("$.username").value("accountlifecycle"));
        db.update("UPDATE steward_sessions SET expires_at=CURRENT_TIMESTAMP WHERE account_id IN " +
                "(SELECT id FROM steward_accounts WHERE username=?)", "accountlifecycle");
        mvc.perform(get("/api/repositories").header("Authorization",token)).andExpect(status().isUnauthorized());
        String renewed = "Bearer " + send("account/login","",body).get("token").asText();
        db.update("UPDATE steward_accounts SET enabled=FALSE WHERE username=?", "accountlifecycle");
        mvc.perform(get("/api/repositories").header("Authorization",renewed)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/account/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void separateAccountJobsHistoryAndSubscriptions() throws Exception {
        mvc.perform(get("/api/repositories")).andExpect(status().isUnauthorized());
        db.update("INSERT INTO repositories(github_repo_id,full_name,default_branch,created_at) VALUES(42,'org/demo','main',CURRENT_TIMESTAMP)");
        String a = register("TesterA"), b = register("TesterB");
        mvc.perform(get("/api/repositories").header("Authorization", a))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        var project = new RepositoryCoordinates("org","demo");
        when(github.getRepository(project)).thenReturn(new GitHubRepository(42,"org/demo","main"));
        when(github.resolveCommit(project,"refs/heads/main")).thenReturn("a".repeat(40));
        String body = "{\"input\":\"org/demo\"}";
        long id = send("repositories",a,body).get("id").asLong();
        assertThat(send("repositories",b,body).get("id").asLong()).isNotEqualTo(id);
        String path = "repositories/"+id+"/";
        send(path+"watch",a,"{\"enabled\":true}");
        when(github.resolveCommit(project,"refs/heads/main")).thenReturn("b".repeat(40));
        watches.check();
        mvc.perform(get("/api/"+path+"watch").header("Authorization",a))
                .andExpect(jsonPath("$.updateAvailable").value(true))
                .andExpect(jsonPath("$.seenSha").value("a".repeat(40)))
                .andExpect(jsonPath("$.headSha").value("b".repeat(40)));
        CountDownLatch proceed = new CountDownLatch(1);
        when(github.listReleases(project)).thenAnswer(args -> {
            proceed.await(5, TimeUnit.SECONDS);
            return List.of();
        });
        var job = send(path+"jobs",a,"{}");
        assertThat(send(path+"jobs",a,"{}").get("id")).isEqualTo(job.get("id"));
        proceed.countDown();
        var result = await(id,a);
        assertThat(result.path("status").asText()).isEqualTo("DONE");
        long run = result.get("runId").asLong();
        mvc.perform(get("/api/"+path+"watch").header("Authorization",a))
                .andExpect(jsonPath("$.updateAvailable").value(false));
        for (String route : List.of(path+"analyses",path+"watch",path+"jobs","analyses/"+run,"analyses/"+run+"/todos")) {
            mvc.perform(get("/api/"+route).header("Authorization", b)).andExpect(status().isNotFound());
        }
        mvc.perform(post("/api/analyses/"+run+"/todos").header("Authorization",b)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"suggestionIds\":[\"s1\"]}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/"+path+"jobs").header("Authorization",b)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        send(path+"jobs",a,"{}");
        assertThat(await(id,a).path("reused").asBoolean()).isTrue();
        send(path+"jobs",a,"{\"refresh\":true}");
        assertThat(await(id,a).get("runId").asLong()).isNotEqualTo(run);
        when(github.resolveCommit(project,"refs/heads/main")).thenReturn("c".repeat(40));
        send(path+"jobs",a,"{}");
        assertThat(await(id,a).path("status").asText()).isEqualTo("DONE");
        watches.check();
        mvc.perform(get("/api/"+path+"watch").header("Authorization",a))
                .andExpect(jsonPath("$.updateAvailable").value(false))
                .andExpect(jsonPath("$.seenSha").value("c".repeat(40)));
        send("account/logout",a,"{}");
        mvc.perform(get("/api/repositories").header("Authorization",a)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/repositories").header("Authorization",b)).andExpect(status().isOk());
    }
}

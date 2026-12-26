const {test, before, after} = require("node:test");
const assert = require("node:assert/strict");
const path = require("node:path");
const {chromium} = require("playwright");

let browser;
before(async () => {
  browser = await chromium.launch({executablePath: process.env.STEWARD_CHROMIUM});
});
after(async () => browser?.close());

const first = {id: 1, fullName: "fixture/first", defaultBranch: "master"};
const second = {id: 2, fullName: "fixture/second", defaultBranch: "main"};
const old = {
  id: 11, repositoryId: 1, createdAt: "2026-01-02T00:00:00Z", baseTag: "v1", defaultBranch: "master",
  headSha: "a".repeat(40), status: "COMPLETED", report: {
    confirmedChanges: [{text: "旧报告", evidenceIds: []}], unknowns: [], evidence: [],
    suggestions: [{id: "s1", text: "核对发布说明", evidenceIds: []}]
  }
};
const latest = {
  ...old, id: 22, defaultBranch: "trunk", baseTag: "v2",
  report: {...old.report, confirmedChanges: [{text: "新报告", quote: "源代码摘录", evidenceIds: []}],
    risks: ["数据库迁移"], modelUsage: {calls: 2, retries: 1, durationMillis: 425}, modelFiles: 15, modelCommits: 8}
};
const todo = {id: 7, suggestionId: "s1", status: "OPEN"};

async function fixture(t, handler, viewport) {
  const page = await browser.newPage({viewport, reducedMotion: "reduce"});
  const errors = [];
  page.setDefaultTimeout(5000);
  page.on("pageerror", e => errors.push(e.message));
  t.after(async () => {
    await page.close();
    assert.deepEqual(errors, []);
  });
  await page.route("**/*", async route => {
    const req = route.request();
    const url = new URL(req.url());
    if (url.origin !== "http://localhost") return route.abort();
    if (!url.pathname.startsWith("/api/")) {
      return route.fulfill({path: path.join(__dirname, "../../main/resources/static",
        url.pathname === "/" ? "index.html" : url.pathname)});
    }
    const key = req.method() + " " + url.pathname.slice(4);
    let value = await handler(key, req, url);
    if (value === undefined) {
      if (key === "GET /account") value = {multiUser: false};
      else if (key === "GET /repositories") value = [first, second];
      else if (key.endsWith("/releases")) {
        const repo = key.startsWith("GET /repositories/1/") ? {...first, defaultBranch: "trunk"} : second;
        value = {...repo, defaultTag: "v1", releases: ["v1", "v2"].map(tag =>
          ({tag, publishedAt: "2026-01-02T00:00:00Z"}))};
      } else if (key.endsWith("/watch")) value = {enabled: false, updateAvailable: false};
      else if (key === "GET /repositories/1/analyses") value = [old];
      else if (key === "GET /repositories/2/analyses") value = [];
      else if (key === "GET /analyses/11") value = old;
      else if (key.endsWith("/jobs") && req.method() === "GET") value = null;
      else if (key.endsWith("/todos") && req.method() === "GET") value = [];
      else errors.push("unexpected request " + key);
    }
    if (value === null) return route.fulfill({status: 204});
    if (value?.httpError) return route.fulfill({status: 502, json: {message: value.httpError}});
    return route.fulfill({json: value});
  });
  await page.goto("http://localhost/");
  return page;
}

test("GS03/10 uses task detail, keeps it on history failure and labels the actual baseline", async t => {
  let submitted;
  const page = await fixture(t, (key, req) => {
    if (key === "POST /repositories/1/jobs") {
      submitted = req.postDataJSON();
      return {id: "job", status: "DONE", detail: latest};
    }
    if (key === "GET /repositories/1/analyses" && submitted) return {httpError: "历史暂不可用"};
    if (key === "GET /analyses/22") throw new Error("completed job must not refetch detail");
  });
  await page.getByText("旧报告").waitFor();
  assert.equal(await page.locator("#current-branch").textContent(), "默认分支 trunk");
  assert.match(await page.locator("#baseline option").first().textContent(), /预览 v1/);
  await page.locator("#analysis-button").click();
  await page.getByText("新报告").waitFor();
  await page.getByText("历史暂不可用").waitFor();
  assert.deepEqual(submitted, {refresh: false});
  assert.match(await page.locator("#report-facts").textContent(), /发布基线v2/);
  assert.match(await page.locator("#report-facts").textContent(), /重试 1 次/);
  assert.equal(await page.getByText("旧报告").count(), 0);
  await page.locator("#pr-draft").click();
  assert.match(await page.locator("#draft").inputValue(), /源代码摘录/);
  assert.match(await page.locator("#draft").inputValue(), /数据库迁移/);
  await page.locator("#release-draft").click();
  assert.match(await page.locator("#draft").inputValue(), /发布说明/);
});

test("GS04 and GS03 preserve one job across a repository switch and hide stale results on failure", async t => {
  const pending = Promise.withResolvers();
  let posts = 0;
  const page = await fixture(t, async (key, req) => {
    if (key === "POST /repositories/1/jobs") {
      posts++;
      assert.deepEqual(req.postDataJSON(), {baselineTag: "v1", targetTag: "v2", refresh: true});
      return pending.promise;
    }
  });
  await page.getByText("旧报告").waitFor();
  await page.locator("#baseline").selectOption("v1");
  await page.locator("#target").selectOption("v2");
  await page.locator("#force-refresh").check();
  await page.locator("#analysis-button").click();
  await page.locator("#repository-list button").last().click();
  await page.locator("#repository-list button").first().click();
  await page.locator("#target option").first().waitFor({state: "attached"});
  assert.equal(await page.locator("#analysis-button").isDisabled(), true);
  assert.equal(await page.locator("#report-panel").isVisible(), false);
  assert.equal(posts, 1);
  pending.resolve({status: "FAILED", errorMessage: "未取得报告"});
  await page.getByText("未取得报告").waitFor();
  assert.equal(await page.locator("#analysis-button").isEnabled(), true);
  assert.equal(await page.locator("#report-panel").isVisible(), false);
});

test("GS08 reopening a report during save cannot restore a stale checkbox", async t => {
  const pending = Promise.withResolvers();
  const page = await fixture(t, key => {
    if (key === "POST /analyses/11/todos") return pending.promise;
    if (key === "POST /analyses/11/todos/7/status") return {...todo, status: "DONE"};
  });
  await page.locator("#suggestions input").check();
  await page.locator("#save-todos").click();
  await page.locator("#history-list button").click();
  await page.getByText("旧报告").waitFor();
  pending.resolve([todo]);
  await page.locator("#suggestions .saved").getByText("已保存").waitFor();
  assert.equal(await page.locator("#suggestions input").isDisabled(), true);
  await page.locator("#suggestions").getByText("完成", {exact:true}).click();
  await page.locator("#suggestions .saved").getByText("已完成").waitFor();
});

test("GS09 registration is not replaced by late repositories, including on mobile", async t => {
  const pending = Promise.withResolvers();
  const page = await fixture(t, key => {
    if (key === "GET /repositories") return pending.promise;
    if (key === "POST /repositories") return second;
  }, {width: 360, height: 780});
  await page.locator("#repository-input").fill(second.fullName);
  await page.locator("#register-button").click();
  await page.locator("#current-repository").getByText(second.fullName).waitFor();
  pending.resolve([first]);
  await page.locator("#repository-list button").nth(1).waitFor();
  assert.equal(await page.locator("#repository-list [aria-current]").getByText(second.fullName).count(), 1);
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
});

test("reload reopens a non-first repository and resumes its job without starting another", async t => {
  let submitted = 0;
  const page = await fixture(t, key => {
    if (key === "POST /repositories/2/jobs") {
      submitted++;
      return {id: "resume", status: "RUNNING"};
    }
    if (key === "GET /repositories/2/jobs" && submitted) {
      return {id: "resume", status: "DONE", detail: {...latest, repositoryId: 2}};
    }
  });
  await page.getByText("旧报告").waitFor();
  await page.locator("#repository-list button").last().click();
  await page.locator("#analysis-button").click();
  await page.getByText("正在分析，可切换仓库，返回后查看结果。").waitFor();
  await page.reload();
  await page.getByText("新报告").waitFor();
  assert.equal(await page.locator("#current-repository").textContent(), second.fullName);
  assert.equal(submitted, 1);
});

test("issue preview stays read-only until confirmed and links the returned state", async t => {
  let published;
  const preview = {repository: first.fullName, title: "核对", body: "依据提交详情"};
  const page = await fixture(t, (key, req) => {
    if (key === "GET /analyses/11/todos") return [todo];
    if (key === "GET /analyses/11/todos/7/issue") return preview;
    if (key === "POST /analyses/11/todos/7/issue") {
      published = req.postDataJSON();
      return {...todo, issueNumber: 42, issueState: "open"};
    }
  });
  await page.getByText("转为 Issue").click();
  await page.getByText("依据提交详情").waitFor();
  assert.equal(published, undefined);
  await page.locator("#issue-token").fill("fixture");
  await page.getByText("确认公开发布").click();
  await page.getByText("#42 开放中").waitFor();
  assert.deepEqual(published, {preview, token: "fixture", confirmed: true});
  assert.equal(await page.locator("#issue-token").inputValue(), "");
});

test("account login, logout and job polling survive a page reload", async t => {
  let polls = 0;
  const page = await fixture(t, (key, req) => {
    if (key === "GET /account") {
      return {multiUser: true, username: req.headers().authorization === "Bearer test" ? "demo": null};
    }
    if (key === "POST /account/login") return {token: "test", username: "demo"};
    if (key === "POST /account/logout") return {};
    if (key === "GET /repositories/1/jobs") {
      polls++;
      return polls === 1 ? {id: "job", status: "RUNNING"} : {id: "job", status: "DONE", detail: latest};
    }
  });
  await page.locator("#account-name").fill("demo");
  await page.locator("#account-password").fill("test-password");
  await page.getByText("登录", {exact:true}).click();
  await page.getByText("新报告").waitFor();
  assert.equal(polls, 2);
  await page.locator("#logout").click();
  await page.locator("#account-form").waitFor();
  assert.equal(await page.locator("#workspace").isVisible(), false);
});

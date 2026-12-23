package com.githubsteward.agent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.agent.Report.ConfirmedChange;
import com.githubsteward.agent.Report.Suggestion;
import com.githubsteward.agent.Report.Unknown;
import com.githubsteward.analysis.AnalysisFacts;
import org.springframework.stereotype.Component;

@Component
public class ReportOutputValidator {
    private static final int MAX_ITEMS = 8;
    private static final int MAX_TEXT = 420;
    private static final Pattern JSON_FENCE = Pattern.compile(
            "```json[ \t]*\\R(.*)\\R```", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern MODEL_FACTS = Pattern.compile(
            "(?i)https?://|www\\.|\\b[a-f0-9]{40,64}\\b|[0-9]+\\s*(?:条提交|个提交|个文件|项测试|commits?\\b|files?\\b)");
    private static final Pattern PACKAGE_OR_TEST_CLAIM = Pattern.compile(
            "(?i)(安装包|下载包).{0,25}(包含|内置|通过|已验证)|测试.{0,14}(通过|已验证)|tests?\\s+passed");

    private final ObjectMapper mapper;

    public ReportOutputValidator(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ValidatedContent validate(String json, EvidenceRegistry evidence, AnalysisFacts facts) {
        if (json == null || json.isBlank() || json.length() > 20_000) {
            throw new InvalidOutput("模型输出为空或超过长度上限");
        }
        String content = json.strip();
        var fence = JSON_FENCE.matcher(content);
        if (fence.matches()) {
            content = fence.group(1);
        }
        try {
            return validateTree(mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(content), evidence, facts);
        } catch (JsonProcessingException error) {
            throw new InvalidOutput("请输出一个可解析的 JSON 对象");
        }
    }

    private ValidatedContent validateTree(JsonNode root, EvidenceRegistry evidence, AnalysisFacts facts) {
        fields(root, Set.of("confirmedChanges", "unknowns", "suggestions"));
        JsonNode confirmed = array(root.get("confirmedChanges"));
        JsonNode suggestions = array(root.get("suggestions"));
        if (facts.baseline() == null && (!confirmed.isEmpty() || !suggestions.isEmpty())) {
            throw new InvalidOutput("无发布基线时，confirmedChanges 和 suggestions 必须为空数组");
        }
        var changes = new ArrayList<ConfirmedChange>();
        for (JsonNode item : confirmed) {
            fields(item, Set.of("text", "evidenceIds"));
            String text = text(item);
            if (PACKAGE_OR_TEST_CLAIM.matcher(text).find()) {
                throw new InvalidOutput("已确认项含下载包或测试结果断言，请把这些内容放入待确认事项");
            }
            changes.add(new ConfirmedChange(text, references(item, evidence, true)));
        }
        var unknowns = new ArrayList<Unknown>();
        for (JsonNode item : array(root.get("unknowns"))) {
            fields(item, Set.of("text"));
            unknowns.add(new Unknown(text(item)));
        }
        var tasks = new ArrayList<Suggestion>();
        for (JsonNode item : suggestions) {
            fields(item, Set.of("text", "evidenceIds"));
            tasks.add(new Suggestion("s" + (tasks.size() + 1), text(item), references(item, evidence, false)));
        }
        return new ValidatedContent(List.copyOf(changes), List.copyOf(unknowns), List.copyOf(tasks));
    }

    private void fields(JsonNode object, Set<String> expected) {
        if (object == null || !object.isObject()) {
            throw new InvalidOutput("模型输出应为约定的 JSON 对象");
        }
        var actual = new HashSet<String>();
        object.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected)) {
            throw new InvalidOutput("模型输出字段与约定不符");
        }
    }

    private JsonNode array(JsonNode node) {
        if (node == null || !node.isArray() || node.size() > MAX_ITEMS) {
            throw new InvalidOutput("约定的列表字段必须为数组且最多包含 8 项");
        }
        return node;
    }

    private String text(JsonNode item) {
        JsonNode node = item.get("text");
        if (node == null || !node.isTextual() || node.asText().isBlank() || node.asText().length() > MAX_TEXT) {
            throw new InvalidOutput("报告条目的 text 必须是非空文字且最多 420 字符");
        }
        if (MODEL_FACTS.matcher(node.asText()).find()) {
            throw new InvalidOutput("模型文字中含 URL、提交 SHA 或改动计数，请在 evidenceIds 中引用证据");
        }
        return node.asText().strip();
    }

    private List<String> references(JsonNode item, EvidenceRegistry evidence, boolean required) {
        var ids = new ArrayList<String>();
        for (JsonNode id : array(item.get("evidenceIds"))) {
            if (!id.isTextual() || evidence.find(id.asText()).isEmpty() || ids.contains(id.asText())) {
                throw new InvalidOutput("证据编号未知或重复，请只用本次可用的证据编号");
            }
            ids.add(id.asText());
        }
        if (required && ids.isEmpty()) {
            throw new InvalidOutput("每个已确认条目都需要至少一个证据编号");
        }
        return List.copyOf(ids);
    }

    public record ValidatedContent(List<ConfirmedChange> confirmedChanges, List<Unknown> unknowns,
                                   List<Suggestion> suggestions) {
    }

    public static final class InvalidOutput extends RuntimeException {
        InvalidOutput(String message) {
            super(message);
        }
    }
}

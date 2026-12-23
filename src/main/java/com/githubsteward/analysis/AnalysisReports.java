package com.githubsteward.analysis;

import java.util.ArrayList;
import java.util.List;

import com.githubsteward.agent.EvidenceRegistry;
import com.githubsteward.agent.Report;
import com.githubsteward.agent.Report.ConfirmedChange;
import com.githubsteward.agent.Report.Suggestion;
import com.githubsteward.agent.Report.Unknown;
import com.githubsteward.agent.ReportOutputValidator.ValidatedContent;
import com.githubsteward.agent.ReportTools;
import com.githubsteward.github.RepositoryCoordinates;

final class AnalysisReports {
    private AnalysisReports() {
    }

    static void registerFacts(RepositoryCoordinates repo, AnalysisFacts facts, EvidenceRegistry evidence) {
        if (facts.comparison() != null) {
            var compare = facts.comparison();
            evidence.record("COMPARE", compare.url(), facts.baseSha() + "..." + facts.headSha(),
                    comparisonText(facts));
        }
        String targetUrl = "https://github.com/" + repo.owner() + "/" + repo.repo() + "/commit/" + facts.headSha();
        evidence.record("TARGET_COMMIT", targetUrl, facts.headSha(), "从 GitHub 解析的默认分支目标提交");
    }

    static Report compose(AnalysisFacts facts, EvidenceRegistry evidence, ReportTools tools, ValidatedContent content) {
        var unknowns = new ArrayList<Unknown>();
        if (facts.baseline() == null) {
            unknowns.add(new Unknown("暂无发布基线，当前记录只能用于准备首次发布。"));
        } else {
            appendComparisonNotes(facts, unknowns);
        }
        unknowns.add(new Unknown("实际下载包的内容和运行测试结果需要单独确认。"));
        var confirmed = new ArrayList<ConfirmedChange>();
        if (facts.comparison() != null) {
            String id = evidence.snapshot().getFirst().id();
            confirmed.add(new ConfirmedChange(comparisonText(facts), List.of(id)));
        }
        if (content != null) {
            unknowns.addAll(content.unknowns());
            if (!hasDivergence(facts)) {
                confirmed.addAll(content.confirmedChanges());
            }
        }

        var tasks = suggestions(facts, evidence, content);
        return new Report(List.copyOf(confirmed), List.copyOf(unknowns), tasks, evidence.snapshot(), tools.trace());
    }

    private static void appendComparisonNotes(AnalysisFacts facts, List<Unknown> unknowns) {
        if (hasDivergence(facts)) {
            unknowns.add(new Unknown("请先确认发布基线与默认分支的提交关系，再决定发布范围。"));
        }
        var coverage = facts.coverage();
        if (coverage.commits() != CompareCoverage.Coverage.COMPLETE
                || coverage.files() != CompareCoverage.Coverage.COMPLETE) {
            unknowns.add(new Unknown("提交或文件覆盖不完整，报告只使用当前取得的数据。"));
        }
    }

    private static List<Suggestion> suggestions(AnalysisFacts facts, EvidenceRegistry evidence, ValidatedContent content) {
        String id = evidence.snapshot().getFirst().id();
        if (facts.baseline() == null) {
            return List.of(new Suggestion("s1", "确认首次发布的版本号和发布清单", List.of(id)));
        }
        if (hasDivergence(facts)) {
            return List.of(new Suggestion("s1", "检查基线 tag 与目标分支的提交关系", List.of(id)));
        }
        if (content != null && !content.suggestions().isEmpty()) {
            return content.suggestions();
        }
        return List.of(new Suggestion("s1", "核对候选发布包的功能和测试结果", List.of(id)),
                new Suggestion("s2", "核对发布说明与本次比较记录", List.of(id)));
    }

    private static boolean hasDivergence(AnalysisFacts facts) {
        if (facts.comparison() == null) {
            return false;
        }
        String status = facts.comparison().status();
        return "behind".equals(status) || "diverged".equals(status);
    }

    private static String comparisonText(AnalysisFacts facts) {
        var compare = facts.comparison();
        return switch (compare.status()) {
            case "identical" -> "基线与目标提交相同，没有差异。";
            case "behind" -> "目标分支落后于发布基线 " + compare.behindBy() + " 条提交。";
            case "diverged" -> "目标分支与发布基线已分叉，领先 " + compare.aheadBy() + " 条、落后 "
                    + compare.behindBy() + " 条提交。";
            default -> "GitHub 显示目标提交领先基线 " + compare.aheadBy() + " 条提交。";
        };
    }
}

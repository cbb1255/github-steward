package com.githubsteward.agent;

import com.githubsteward.analysis.AnalysisFacts;

public interface ReportAgent {
    boolean available();

    String generate(AnalysisFacts facts, EvidenceRegistry evidence, ReportTools tools, String feedback);

    final class Failure extends RuntimeException {
        private final String code;

        public Failure(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() { return code; }
    }
}

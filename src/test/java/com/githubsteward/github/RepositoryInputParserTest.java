package com.githubsteward.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class RepositoryInputParserTest {
    @ParameterizedTest
    @CsvSource({
            "' cbb1255/usagetime ',cbb1255,usagetime",
            "https://github.com/cbb1255/usagetime.git/,cbb1255,usagetime",
            "https://GitHub.COM:443/Acme/Docs_2.0,Acme,Docs_2.0",
            "org/.github,org,.github",
            "org/demo/,org,demo"
    })
    void parsesBothFormats(String input, String owner, String repo) {
        assertThat(RepositoryInputParser.parse(input)).isEqualTo(new RepositoryCoordinates(owner, repo));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "owner/", "owner//repo", "owner/.git", "owner/.", "owner/..",
            "owner/repo//", "owner/repo/issues", "http://github.com/a/b", "https://example.com/a/b",
            "https://github.com:8443/a/b", "https://me@github.com/a/b", "https://github.com/a/b?x=1",
            "https://github.com/a/b#readme", "https://github.com/a/%62", "https://github.com/a/b?",
            "https://github.com/a/b#", "https://github.com./a/b", "https://github.com/a\\b"})
    void rejectsInvalidInput(String input) {
        assertThatIllegalArgumentException().isThrownBy(() -> RepositoryInputParser.parse(input));
    }
}

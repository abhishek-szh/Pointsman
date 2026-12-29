package io.flowforge.common.workflow;

import static io.flowforge.common.workflow.Graphs.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConditionTest {

    private static final String CONTEXT = "{'input':{'amount':10.0,'tags':['a','b'],'name':'alice'},'nodes':{'fetch':{'status':200}}}".replace('\'', '"');

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            nodes.fetch.status | EQ       | 200     | true
            input.amount       | EQ       | 10      | true
            input.amount       | GT       | 9.99    | true
            input.amount       | LTE      | 9       | false
            input.name         | NE       | "bob"   | true
            input.name         | CONTAINS | "lic"   | true
            input.tags         | CONTAINS | "b"     | true
            input.tags.0       | EQ       | "a"     | true
            input.missing      | EXISTS   | 0       | false
            input.missing      | GT       | 1       | false
            input.missing      | NE       | 1       | true
            """)
    void evaluates(String source, String operator, String value, boolean expected) {
        var condition = Condition.parse(json("{\"source\":\"%s\",\"operator\":\"%s\",\"value\":%s}".formatted(source, operator, value)));
        assertThat(condition.evaluate(json(CONTEXT))).isEqualTo(expected);
    }

    @Test
    void refusesToOrderTextAgainstNumbers() {
        var condition = Condition.parse(json("{\"source\":\"input.name\",\"operator\":\"GT\",\"value\":1}"));
        assertThatThrownBy(() -> condition.evaluate(json(CONTEXT))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("alice");
    }

    @Test
    void refusesSourcesOutsideInputAndNodes() {
        assertThatThrownBy(() -> Condition.parse(json("{\"source\":\"T(java.lang.Runtime)\",\"operator\":\"EQ\",\"value\":1}")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

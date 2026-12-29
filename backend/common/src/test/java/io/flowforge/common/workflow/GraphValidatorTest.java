package io.flowforge.common.workflow;

import static io.flowforge.common.workflow.Graphs.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.flowforge.common.workflow.GraphValidator.Code;
import java.util.List;
import org.junit.jupiter.api.Test;

class GraphValidatorTest {

    private static final String READS_A = "{\"source\":\"nodes.a.ok\",\"operator\":\"EQ\",\"value\":true}";

    private static List<Code> codes(WorkflowGraph graph) {
        return GraphValidator.validate(graph).stream().map(GraphValidator.Problem::code).toList();
    }

    @Test
    void acceptsDiamondWithConditionAndDelay() {
        var graph = graph(List.of(task("a"), node("c", NodeType.CONDITION, READS_A), task("b"),
                node("d", NodeType.DELAY, "{\"delaySeconds\":5}"), task("e")), "a>c", "c>b:true", "c>d:false", "b>e", "d>e");
        assertThat(GraphValidator.validate(graph)).isEmpty();
    }

    @Test
    void rejectsEmptyWorkflow() {
        assertThat(codes(graph(List.of()))).containsExactly(Code.EMPTY);
    }

    @Test
    void namesTheNodesOfACycle() {
        var problems = GraphValidator.validate(graph(List.of(task("a"), task("b"), task("c"), task("d")), "a>b", "b>c", "c>b"));
        assertThat(problems).singleElement().satisfies(p -> {
            assertThat(p.code()).isEqualTo(Code.CYCLE);
            assertThat(p.message()).contains("b, c").doesNotContain("a,");
        });
    }

    @Test
    void rejectsSelfDependency() {
        assertThat(codes(graph(List.of(task("a")), "a>a"))).containsExactly(Code.CYCLE);
    }

    @Test
    void rejectsUnknownNodesDuplicatesAndRepeatedEdges() {
        assertThat(codes(graph(List.of(task("a"), task("a"), task("b")), "a>ghost", "a>b", "a>b")))
                .containsExactly(Code.DUPLICATE_NODE, Code.UNKNOWN_NODE, Code.DUPLICATE_EDGE);
    }

    @Test
    void branchLabelsBelongToConditionsOnly() {
        assertThat(codes(graph(List.of(task("a"), task("b")), "a>b:true"))).containsExactly(Code.INVALID_BRANCH);
        assertThat(codes(graph(List.of(task("a"), node("c", NodeType.CONDITION, READS_A), task("b")), "a>c", "c>b")))
                .containsExactly(Code.INVALID_BRANCH);
    }

    @Test
    void conditionMayOnlyReadNodesThatRunBeforeIt() {
        assertThat(codes(graph(List.of(task("a"), node("c", NodeType.CONDITION, READS_A)), "c>a:true")))
                .containsExactly(Code.INVALID_REFERENCE);
    }

    @Test
    void reportsMissingConfiguration() {
        assertThat(codes(graph(List.of(node("c", NodeType.CONDITION, "{}"), node("d", NodeType.DELAY, "{\"delaySeconds\":0}")))))
                .containsExactly(Code.INVALID_CONFIG, Code.INVALID_CONFIG);
    }
}

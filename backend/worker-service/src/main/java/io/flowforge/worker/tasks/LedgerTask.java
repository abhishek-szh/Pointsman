package io.flowforge.worker.tasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.flowforge.worker.PermanentTaskException;
import io.flowforge.worker.TaskContext;
import io.flowforge.worker.TaskHandler;
import java.math.BigDecimal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Books {@code amount} on {@code account}. Reference for an idempotent side effect: the key and the business data are
 * written in one statement, so an attempt repeated after a crash finds the earlier entry and books nothing.
 */
@Component
class LedgerTask implements TaskHandler {

    private final JdbcClient jdbc;

    LedgerTask(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String type() {
        return "ledger.record";
    }

    @Override
    public JsonNode execute(TaskContext context) throws PermanentTaskException, InterruptedException {
        String account = context.requireText("account");
        BigDecimal amount;
        try {
            amount = new BigDecimal(context.requireText("amount"));
        } catch (NumberFormatException e) {
            throw new PermanentTaskException("'amount' must be a number", e);
        }
        boolean booked = jdbc.sql("""
                INSERT INTO ledger_entries (idempotency_key, organization_id, account, amount) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                .params(context.idempotencyKey(), context.organizationId(), account, amount).update() == 1;
        context.log().accept(booked ? "Booked " + amount + " on " + account : "Already booked by an earlier attempt");
        // Optional pause after the effect and before the result is stored: the window in which a crash causes a repeat.
        Thread.sleep(context.config().path("holdMs").asLong(0));
        return JsonNodeFactory.instance.objectNode().put("booked", booked).put("account", account).put("amount", amount);
    }
}

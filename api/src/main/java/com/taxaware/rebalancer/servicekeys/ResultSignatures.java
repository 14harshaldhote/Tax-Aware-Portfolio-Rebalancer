package com.taxaware.rebalancer.servicekeys;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Checks the quant engine's signature on a solved proposal (optimization_run.result_signed), made by
 * {@code sign_result} in app/signing.py. The signed envelope names the run, the portfolio and the
 * portfolio version it was solved for, so a result cannot be moved to another run or replayed later.
 */
public final class ResultSignatures {

    public static final String KIND = "OPTIMIZATION_RESULT";
    /** Only the quant engine (and its worker, which shares its key) may sign results. */
    public static final Set<String> SIGNERS = Set.of("quant");

    /** Why a stored result fails its check. */
    public enum Failure { UNSIGNED, BAD_SIGNATURE, WRONG_RUN, CHANGED }

    /** The outcome: the signed result JSON, or a failure. */
    public record Checked(String resultJson, Failure failure) {
        public boolean ok() {
            return failure == null;
        }
    }

    private ResultSignatures() {
    }

    public static Checked check(ServiceKeys keys, long runId, long portfolioId, Long basedOnVersion, byte[] signed,
                                byte[] signature, String keyId) {
        if (signed == null || signature == null || keyId == null) {
            return new Checked(null, Failure.UNSIGNED);
        }
        if (!keys.verify(keyId, signed, signature, SIGNERS)) {
            return new Checked(null, Failure.BAD_SIGNATURE);
        }
        Map<String, String> envelope;
        try {
            envelope = SignedMap.decode(signed);
        } catch (IllegalArgumentException e) {
            return new Checked(null, Failure.BAD_SIGNATURE);
        }
        String version = basedOnVersion == null ? "" : basedOnVersion.toString();
        if (!KIND.equals(envelope.get("kind")) || !Long.toString(runId).equals(envelope.get("run_id"))
                || !Long.toString(portfolioId).equals(envelope.get("portfolio_id"))
                || !version.equals(envelope.get("based_on_version")) || !Objects.equals(keyId, envelope.get("key_id"))
                || envelope.get("result") == null) {
            return new Checked(null, Failure.WRONG_RUN);
        }
        return new Checked(envelope.get("result"), null);
    }
}

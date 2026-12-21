package app.partydeck;

/**
 * Sendspin section 9.1. All timestamps and offsets are monotonic microseconds.
 * Each update uses the tightest round-trip bound in an eight-exchange burst.
 */
final class SpinClock {
    private int replies, samples;
    private long bestError, bestTime, bestOffset, updated;
    private double offset, rate, offsetVariance, covariance, rateVariance;
    private boolean compensate;

    boolean synced() { return samples != 0; }

    void resetBurst() {
        replies = 0;
        bestError = Long.MAX_VALUE;
    }

    // Returns true when the burst supplies a valid sample. A timeout discards the burst.
    boolean observe(long sent, long receivedByServer, long sentByServer, long received) {
        if (replies == 0) resetBurst();
        long error = ((received - sent) - (sentByServer - receivedByServer)) / 2;
        if (error > 0 && error < bestError) {
            bestTime = received;
            bestError = error;
            bestOffset = ((receivedByServer - sent) + (sentByServer - received)) / 2;
        }
        if (++replies < 8) return false;
        boolean valid = bestError != Long.MAX_VALUE && (!synced() || bestTime > updated);
        if (valid) update(bestTime, bestOffset, bestError);
        resetBurst();
        return valid;
    }

    private void update(long time, long measured, long error) {
        double dt = time - updated;
        updated = time;
        double noise = 0.25 * error * error;
        if (samples < 2) {
            if (samples == 1) {
                rate = (measured - offset) / dt;
                rateVariance = (offsetVariance + noise) / (dt * dt);
            }
            offset = measured;
            offsetVariance = noise;
            samples++;
            return;
        }

        // Predict the offset and covariance under constant drift.
        offset += rate * dt;
        offsetVariance += dt * (2 * covariance + dt * rateVariance);
        covariance += dt * rateVariance;
        rateVariance += dt * 1e-22;
        double residual = measured - offset;
        if (samples < 100) {
            samples++;
        } else if (Math.abs(residual) > 3.0 * error) {
            offsetVariance *= 4;
            covariance *= 4;
            rateVariance *= 4;
        }

        // Scalar observation of a two-component state. Only apply significant drift.
        double uncertainty = offsetVariance + noise;
        double offsetGain = offsetVariance / uncertainty;
        double rateGain = covariance / uncertainty;
        offset += offsetGain * residual;
        rate += rateGain * residual;
        rateVariance -= rateGain * covariance;
        covariance *= noise / uncertainty;
        offsetVariance *= noise / uncertainty;
        compensate = rate * rate > 4 * rateVariance;
    }

    long localTime(long serverUs) {
        double drift = compensate ? rate : 0;
        double result = (serverUs - offset + drift * updated) / (1 + drift);
        return result < 0 ? -Math.round(-result) : Math.round(result);
    }
}

package kr.devslab.apilog.spi;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Length limits of the bounded text columns of {@code api_log}, and the
 * truncation every bundled backend writer applies before it inserts a row.
 *
 * <p>The bundled DDL declares {@code request_id VARCHAR(36)} and
 * {@code endpoint VARCHAR(255)}. PostgreSQL rejects a longer value instead of
 * cutting it, so without this step a call to a URL with a long query string
 * (or an event published with a caller-chosen long request id) would lose its
 * whole log row. A shortened value keeps the row.
 *
 * <p>The limits are configurable because not every application uses the
 * bundled DDL. A table created by Hibernate ({@code ddl-auto}) or by the
 * application's own migration can have wider columns, and cutting at 36 / 255
 * there would throw away data the column could have stored. Set
 * {@code api.log.limits.request-id} / {@code api.log.limits.endpoint} to the
 * real widths, or to {@code 0} ({@link #UNLIMITED}) to switch the truncation
 * off for that column. The starter registers one instance built from those
 * properties; the bundled writers use it.
 *
 * <p>Lengths are counted in UTF-16 code units, which is never fewer than the
 * number of characters PostgreSQL counts, and a cut never splits a surrogate
 * pair.
 */
@Slf4j
public final class ApiLogColumnLimits {

    /** Default limit for {@code api_log.request_id}: its width in the bundled DDL. */
    public static final int REQUEST_ID_MAX_LENGTH = 36;

    /** Default limit for {@code api_log.endpoint}: its width in the bundled DDL. */
    public static final int ENDPOINT_MAX_LENGTH = 255;

    /** Limit value that means "do not truncate this column". */
    public static final int UNLIMITED = 0;

    private final int requestIdMaxLength;
    private final int endpointMaxLength;
    private final AtomicBoolean requestIdWarned = new AtomicBoolean();
    private final AtomicBoolean endpointWarned = new AtomicBoolean();

    /**
     * @param requestIdMaxLength longest {@code request_id} stored, in
     *                           characters; {@link #UNLIMITED} for no limit
     * @param endpointMaxLength  longest {@code endpoint} stored, in characters;
     *                           {@link #UNLIMITED} for no limit
     * @throws IllegalArgumentException if a limit is negative
     */
    public ApiLogColumnLimits(int requestIdMaxLength, int endpointMaxLength) {
        this.requestIdMaxLength = checked(requestIdMaxLength, "api.log.limits.request-id");
        this.endpointMaxLength = checked(endpointMaxLength, "api.log.limits.endpoint");
    }

    /** The limits that match the bundled DDL: 36 / 255. */
    public static ApiLogColumnLimits defaults() {
        return new ApiLogColumnLimits(REQUEST_ID_MAX_LENGTH, ENDPOINT_MAX_LENGTH);
    }

    private static int checked(int maxLength, String property) {
        if (maxLength < 0) {
            throw new IllegalArgumentException(property + " must be 0 (no truncation) or a positive "
                    + "number of characters, but was " + maxLength);
        }
        return maxLength;
    }

    /** The configured limit for {@code request_id}; {@link #UNLIMITED} means none. */
    public int requestIdMaxLength() {
        return requestIdMaxLength;
    }

    /** The configured limit for {@code endpoint}; {@link #UNLIMITED} means none. */
    public int endpointMaxLength() {
        return endpointMaxLength;
    }

    /** Returns {@code requestId} cut to the configured limit. {@code null} stays {@code null}. */
    public String requestId(String requestId) {
        return fit(requestId, requestIdMaxLength, "request_id", requestIdWarned);
    }

    /** Returns {@code endpoint} cut to the configured limit. {@code null} stays {@code null}. */
    public String endpoint(String endpoint) {
        return fit(endpoint, endpointMaxLength, "endpoint", endpointWarned);
    }

    private static String fit(String value, int maxLength, String column, AtomicBoolean warned) {
        if (value == null || maxLength == UNLIMITED || value.length() <= maxLength) {
            return value;
        }
        int end = maxLength;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        if (warned.compareAndSet(false, true)) {
            log.warn("api_log.{} is limited to {} characters (api.log.limits.*); a value of {} characters "
                            + "was truncated. Further truncations of this column are logged at DEBUG level.",
                    column, maxLength, value.length());
        } else {
            log.debug("api_log.{} value of {} characters truncated to {}", column, value.length(), end);
        }
        return value.substring(0, end);
    }
}

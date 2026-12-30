package kr.devslab.apilog.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Top-level configuration namespace for the api-log starter.
 *
 * <p>v0.6.0 — the {@code schema.management} property still applies to the
 * JPA / MyBatis backends (both run a JDBC initializer). The R2DBC backend has
 * its own toggle ({@code api.log.r2dbc.schema.enabled}) because reactive
 * initialization runs against a {@code ConnectionFactory} rather than a
 * {@code DataSource}.
 */
@ConfigurationProperties(prefix = "api.log")
public class ApiLogProperties {

    /**
     * Master switch — when false no api-log beans are registered (listener,
     * writer, schema initializer, HTTP utilities). Default: true.
     */
    private boolean enabled = true;

    /**
     * How the {@code api_log} table's schema is provisioned. See {@link Schema}.
     * Applies to the JPA + MyBatis backends. The R2DBC backend uses its own
     * reactive initializer keyed off {@code api.log.r2dbc.schema.enabled}.
     */
    private Schema schema = new Schema();

    /**
     * Length limits applied to {@code request_id} and {@code endpoint} before
     * a row is written. See {@link Limits}.
     */
    private Limits limits = new Limits();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Schema getSchema() {
        return schema;
    }

    public void setSchema(Schema schema) {
        this.schema = schema;
    }

    public Limits getLimits() {
        return limits;
    }

    public void setLimits(Limits limits) {
        this.limits = limits;
    }

    /**
     * How long the two bounded text columns of {@code api_log} may be before
     * the bundled writers cut the value. The defaults are the column widths of
     * the bundled DDL. Raise them when your {@code api_log} table has wider
     * columns (a table created by Hibernate's {@code ddl-auto}, or by your own
     * migration); {@code 0} switches the truncation off for that column.
     */
    public static class Limits {

        /**
         * Longest {@code request_id} stored, in characters. Longer values are
         * cut to this length. {@code 0} disables the truncation. Default: 36,
         * the width of the column in the bundled DDL.
         */
        private int requestId = 36;

        /**
         * Longest {@code endpoint} stored, in characters. Longer values are
         * cut to this length. {@code 0} disables the truncation. Default: 255,
         * the width of the column in the bundled DDL.
         */
        private int endpoint = 255;

        public int getRequestId() {
            return requestId;
        }

        public void setRequestId(int requestId) {
            this.requestId = requestId;
        }

        public int getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(int endpoint) {
            this.endpoint = endpoint;
        }
    }

    public static class Schema {
        /**
         * Schema management strategy for the {@code api_log} table.
         *
         * <ul>
         *   <li><b>BUILTIN</b> (default) — the starter runs the bundled DDL on
         *       application startup. The SQL uses {@code IF NOT EXISTS}, so it's
         *       idempotent and safe to leave on every boot.
         *       Use this if you don't have (or don't want) Flyway / Liquibase
         *       in your project.</li>
         *   <li><b>NONE</b> — the starter does not touch the schema. Apply the
         *       DDL yourself (see <a href="https://api-log.devslab.kr/reference/schema/">api-log.devslab.kr/reference/schema</a>).
         *       Use this if your team's policy is that third-party libraries
         *       must never touch the schema.</li>
         *   <li><b>FLYWAY</b> — the starter registers a
         *       {@code FlywayConfigurationCustomizer} that appends
         *       {@code classpath:db/api-log} to Flyway's locations, so the
         *       bundled {@code V1.0__create_api_log.sql} runs alongside your
         *       own migrations and gets recorded in
         *       {@code flyway_schema_history}. Requires
         *       {@code org.flywaydb:flyway-core} on the classpath (the starter
         *       declares it as optional, so the consumer must add it). Only
         *       applies when the JPA backend is in use.</li>
         * </ul>
         */
        private Management management = Management.BUILTIN;

        public Management getManagement() {
            return management;
        }

        public void setManagement(Management management) {
            this.management = management;
        }

        public enum Management {
            BUILTIN,
            NONE,
            FLYWAY
        }
    }
}

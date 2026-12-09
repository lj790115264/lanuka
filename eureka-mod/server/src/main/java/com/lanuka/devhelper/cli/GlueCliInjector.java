package com.lanuka.devhelper.cli;

import com.lanuka.devhelper.config.DevHelperProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Appends the DevCli helper class to remote GLUE_GROOVY script sources so that
 * scripts running on xxl-job executors can invoke registered services by name.
 *
 * The GLUE protocol carries only source text - there is no binding mechanism
 * - so a class definition is the only clean channel. The helper is appended
 * AFTER the user's class (GroovyClassLoader.parseClass returns the first
 * class, which must stay the IJobHandler subclass), and talks back to this
 * DevHelper over HTTP in CLI raw-proxy mode (target status/body passed
 * through verbatim, so the helper needs no JSON parsing).
 *
 * The template lives in glue/devcli-helper.groovy; BASE/TOKEN placeholders
 * are filled from devhelper.cli.public-url / devhelper.admin.token.
 */
public final class GlueCliInjector {

    private static final Logger log = LoggerFactory.getLogger(GlueCliInjector.class);

    private static final String TEMPLATE_RESOURCE = "/glue/devcli-helper.groovy";
    private static volatile String template;

    private GlueCliInjector() {
    }

    /**
     * Returns the dispatchable source: user source + injected helper.
     * Skipped when the helper is disabled or the source already defines DevCli.
     */
    public static String inject(DevHelperProperties props, String glueSource) {
        if (!props.getCli().isGlueHelperEnabled() || glueSource.contains("class DevCli")) {
            return glueSource;
        }
        String tpl = template();
        String base = props.getCli().getPublicUrl();
        if (base == null || base.trim().isEmpty()) {
            base = "http://localhost:8761";
        }
        String token = props.getAdmin().getToken() == null ? ""
                : props.getAdmin().getToken().replace("\\", "\\\\").replace("'", "\\'");
        String injected = glueSource + "\n\n" + tpl
                .replace("__DEVCLI_BASE__", base.trim())
                .replace("__DEVCLI_TOKEN__", token);
        log.debug("[CLI] injected DevCli helper into remote GLUE source ({} -> {} chars)",
                glueSource.length(), injected.length());
        return injected;
    }

    private static String template() {
        String cached = template;
        if (cached != null) {
            return cached;
        }
        synchronized (GlueCliInjector.class) {
            if (template == null) {
                try (InputStream in = GlueCliInjector.class.getResourceAsStream(TEMPLATE_RESOURCE)) {
                    if (in == null) {
                        throw new IllegalStateException("missing classpath resource " + TEMPLATE_RESOURCE);
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        bos.write(buf, 0, n);
                    }
                    template = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    throw new IllegalStateException("cannot read " + TEMPLATE_RESOURCE, e);
                }
            }
            return template;
        }
    }
}

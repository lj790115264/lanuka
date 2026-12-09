// ===== DevHelper CLI helper（DevHelper 自动注入，请勿编辑；脚本自带 DevCli 同名类时不会注入）=====
// 按服务名直调 Eureka 注册服务：DevCli.get(app, path) / post(app, path, body[, headers]) /
// put(app, path, body) / delete(app, path) / request(app, method, path, body, headers) / apps()
// 结果 Map：r.status / r.body / r.ok / r.instanceId / r.json()（json() 解析失败时回落为 body 字符串）
class DevCli {
    static final String BASE = '__DEVCLI_BASE__'
    static final String TOKEN = '__DEVCLI_TOKEN__'

    static String esc(Object s) {
        if (s == null) { return '' }
        s.toString().replace('\\', '\\\\').replace('"', '\\"').replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
    }

    /** 手工序列化请求 JSON（执行器 classpath 不保证有 groovy-json；headers 仅支持一层字符串键值） */
    static String toJson(Map spec) {
        def sb = new StringBuilder('{')
        def first = true
        spec.each { k, v ->
            if (!first) { sb.append(',') }
            first = false
            sb.append('"').append(esc(k)).append('":')
            if (v instanceof Map) {
                sb.append('{')
                def f2 = true
                v.each { k2, v2 ->
                    if (!f2) { sb.append(',') }
                    f2 = false
                    sb.append('"').append(esc(k2)).append('":"').append(esc(v2)).append('"')
                }
                sb.append('}')
            } else if (v instanceof Boolean || v instanceof Number) {
                sb.append(v.toString())
            } else {
                sb.append('"').append(esc(v)).append('"')
            }
        }
        sb.append('}')
        return sb.toString()
    }

    /** JsonSlurper（groovy-json）与 Jackson 均可能缺失；反射加载，编译期不解析、缺失时回落为原始字符串 */
    static Object parseJson(String text) {
        if (text == null || text.trim().isEmpty()) { return text }
        try {
            def cls = Class.forName('groovy.json.JsonSlurper')
            return cls.getDeclaredConstructor().newInstance().parseText(text)
        } catch (Throwable ignore) { }
        try {
            def cls = Class.forName('com.fasterxml.jackson.databind.ObjectMapper')
            return cls.getDeclaredConstructor().newInstance().readValue(text, Object.class)
        } catch (Throwable ignore) { }
        return text
    }

    /** raw 模式：DevHelper 直接回目标的 status/body，脚本端零解析成本 */
    static Map request(String app, String method, String path, String body, Map headers) {
        def payload = ['app': app, 'method': method ?: 'GET', 'path': path, 'raw': true]
        if (body != null) { payload.body = body }
        if (headers != null) { payload.headers = headers }
        def conn = new URL(BASE + '/admin/api/cli/invoke').openConnection()
        conn.requestMethod = 'POST'
        conn.doOutput = true
        conn.connectTimeout = 3000
        conn.readTimeout = 30000
        conn.setRequestProperty('Content-Type', 'application/json;charset=UTF-8')
        if (TOKEN) { conn.setRequestProperty('X-Admin-Token', TOKEN) }
        conn.outputStream.withCloseable { it.write(toJson(payload).getBytes('UTF-8')) }
        def code = conn.responseCode
        def ins = code < 400 ? conn.inputStream : conn.errorStream
        def text = ins == null ? '' : ins.getText('UTF-8')
        return [status: code, body: text, ok: code >= 200 && code < 300,
                instanceId: conn.getHeaderField('X-Devhelper-Instance'),
                json: { -> parseJson(text) }]
    }

    static Map apps() {
        def conn = new URL(BASE + '/admin/api/cli/apps').openConnection()
        conn.connectTimeout = 3000
        conn.readTimeout = 30000
        conn.setRequestProperty('Accept', 'application/json')
        if (TOKEN) { conn.setRequestProperty('X-Admin-Token', TOKEN) }
        def code = conn.responseCode
        def ins = code < 400 ? conn.inputStream : conn.errorStream
        def text = ins == null ? '' : ins.getText('UTF-8')
        return [status: code, body: text, ok: code >= 200 && code < 300, json: { -> parseJson(text) }]
    }

    static get(String app, String path) { request(app, 'GET', path, null, null) }
    static post(String app, String path, String body) { request(app, 'POST', path, body, null) }
    static post(String app, String path, String body, Map headers) { request(app, 'POST', path, body, headers) }
    static put(String app, String path, String body) { request(app, 'PUT', path, body, null) }
    static delete(String app, String path) { request(app, 'DELETE', path, null, null) }
}

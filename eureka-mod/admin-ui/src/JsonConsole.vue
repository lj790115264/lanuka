<template>
  <el-container class="json-layout">
    <el-header class="json-header">
      <div class="header-left">
        <el-button text class="back-btn" @click="goHome">
          <el-icon><Back /></el-icon> 模块首页
        </el-button>
        <span class="logo">JSON 工具</span>
        <span class="sub">格式化 · 校验 · 结构化对比 · 转义,纯浏览器本地处理</span>
      </div>
      <div class="header-right">
        <span class="hint">不发起任何网络请求</span>
      </div>
    </el-header>

    <el-main>
      <el-tabs v-model="tab">
        <!-- ================= 格式化 / 校验 ================= -->
        <el-tab-pane label="格式化 / 校验" name="format">
          <div class="toolbar">
            <span class="opt-label">缩进</span>
            <el-radio-group v-model="indent" size="small">
              <el-radio-button :value="2">2 空格</el-radio-button>
              <el-radio-button :value="4">4 空格</el-radio-button>
            </el-radio-group>
            <el-checkbox v-model="asciiOnly" size="small">非 ASCII 转 \uXXXX</el-checkbox>
            <span class="spacer"></span>
            <el-button type="primary" @click="formatJson">格式化</el-button>
            <el-button @click="minifyJson">压缩</el-button>
            <el-button @click="validateNow">校验</el-button>
            <el-divider direction="vertical" />
            <el-button @click="escapeText">转义</el-button>
            <el-button @click="unescapeText">反转义</el-button>
            <el-divider direction="vertical" />
            <el-button @click="copyInput">复制</el-button>
            <el-button type="danger" plain @click="clearInput">清空</el-button>
          </div>

          <el-input
            v-model="input"
            type="textarea"
            :rows="16"
            resize="vertical"
            class="mono editor"
            placeholder="粘贴 JSON 文本…（输入时自动校验，Ctrl+Z 可撤销）"
          />

          <!-- 实时校验结果 -->
          <div v-if="liveCheck" class="validate-box" :class="liveCheck.ok ? 'is-ok' : 'is-error'">
            <template v-if="liveCheck.ok">✓ 合法 JSON · {{ describeValue(liveCheck.value) }}</template>
            <template v-else>
              <div>
                ✗ 非法 JSON：{{ liveCheck.message }}
                <span v-if="liveCheck.line !== undefined" class="pos">第 {{ liveCheck.line }} 行 第 {{ liveCheck.column }} 列附近</span>
              </div>
              <pre v-if="liveCheck.excerpt" class="excerpt">{{ liveCheck.excerpt }}</pre>
            </template>
          </div>
        </el-tab-pane>

        <!-- ================= 对比 ================= -->
        <el-tab-pane label="对比" name="diff">
          <div class="toolbar">
            <span class="opt-label">格式</span>
            <el-radio-group v-model="diffFormat" size="small">
              <el-radio-button value="json">JSON</el-radio-button>
              <el-radio-button value="yaml">YAML</el-radio-button>
            </el-radio-group>
            <el-button type="primary" @click="runDiff">对比</el-button>
            <el-button @click="swapSides">交换左右</el-button>
            <el-button @click="clearDiff">清空</el-button>
            <span class="hint">结构化对比：对象按键名（键序无关），数组按索引逐元素，缩进/注释/空行差异不误报</span>
          </div>

          <div class="diff-editors">
            <div class="diff-pane">
              <div class="pane-head">
                <span>左侧（原始）</span>
                <span class="pane-state" :class="{ bad: leftStateText.startsWith('✗') }">{{ leftStateText }}</span>
              </div>
              <el-input
                v-model="leftInput"
                type="textarea"
                :rows="12"
                resize="vertical"
                class="mono editor"
                placeholder="左侧 JSON…"
              />
            </div>
            <div class="diff-pane">
              <div class="pane-head">
                <span>右侧（新值）</span>
                <span class="pane-state" :class="{ bad: rightStateText.startsWith('✗') }">{{ rightStateText }}</span>
              </div>
              <el-input
                v-model="rightInput"
                type="textarea"
                :rows="12"
                resize="vertical"
                class="mono editor"
                placeholder="右侧 JSON…"
              />
            </div>
          </div>

          <!-- 差异结果 -->
          <template v-if="diffRan">
            <div v-if="diffTree.length === 0" class="validate-box is-ok">✓ 两份 {{ diffFormat.toUpperCase() }} 文档语义完全一致</div>
            <template v-else>
              <div class="diff-summary">
                共 {{ leafCount }} 处差异：<span class="d-added">新增 {{ addedCount }}</span> ·
                <span class="d-removed">删除 {{ removedCount }}</span> ·
                <span class="d-changed">修改 {{ changedCount }}</span>
                <template v-if="typeChangedCount"> · <span class="d-type-changed">类型变更 {{ typeChangedCount }}</span></template>
              </div>
              <el-tree :data="diffTree" default-expand-all :expand-on-click-node="false" class="diff-tree">
                <template #default="{ data }">
                  <span v-if="data.type === 'branch'" class="diff-branch">{{ data.label }}</span>
                  <span v-else class="diff-node" :class="'d-' + data.type" :title="data.path">
                    <el-tag size="small" effect="plain" :type="tagType(data.type)" class="diff-tag">{{ tagLabel(data.type) }}</el-tag>
                    <span class="diff-path">{{ data.label }}</span>
                    <span v-if="data.type === 'changed'" class="diff-values">
                      <span class="old-value">{{ preview(data.left) }}</span>
                      <span class="arrow">→</span>
                      <span class="new-value">{{ preview(data.right) }}</span>
                    </span>
                    <span v-else-if="data.type === 'added'" class="diff-values"><span class="new-value">{{ preview(data.right) }}</span></span>
                    <span v-else-if="data.type === 'removed'" class="diff-values"><span class="old-value">{{ preview(data.left) }}</span></span>
                    <span v-else-if="data.type === 'type-changed'" class="diff-values">
                      <span class="old-value">{{ typeName(data.left) }} {{ preview(data.left) }}</span>
                      <span class="arrow">→</span>
                      <span class="new-value">{{ typeName(data.right) }} {{ preview(data.right) }}</span>
                    </span>
                  </span>
                </template>
              </el-tree>
            </template>
          </template>
        </el-tab-pane>
      </el-tabs>
    </el-main>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Back } from '@element-plus/icons-vue'
import { load as yamlLoad } from 'js-yaml'

const tab = ref('format')

function goHome() {
  location.hash = '#/'
}

// ------ 校验：包装 JSON.parse，从错误消息中提取行/列并生成出错行摘录 ------

/** checkJson 的结果：ok 为 true 时带解析值，否则带消息与定位。 */
interface CheckResult {
  ok: boolean
  value?: unknown
  message?: string
  line?: number
  column?: number
  excerpt?: string
}

/** 解析 JSON，失败时尽力从 V8 错误消息提取 行/列（新旧两种消息格式兼容）。 */
function checkJson(text: string): CheckResult {
  try {
    return { ok: true, value: JSON.parse(text) }
  } catch (e) {
    const msg = (e as Error).message || String(e)
    const r: CheckResult = { ok: false, message: msg }
    // 新版 V8 直接给出 "line X column Y"
    const lc = msg.match(/line (\d+) column (\d+)/)
    if (lc) {
      r.line = Number(lc[1])
      r.column = Number(lc[2])
    } else {
      // 旧版 V8 只有 "position N"，换算为 1-based 行/列
      const pm = msg.match(/position (\d+)/)
      if (pm) {
        const pos = Math.min(Number(pm[1]), text.length)
        let line = 1
        let col = 1
        for (let i = 0; i < pos; i++) {
          if (text.charCodeAt(i) === 10) {
            line++
            col = 1
          } else {
            col++
          }
        }
        r.line = line
        r.column = col
      }
    }
    if (r.line !== undefined) r.excerpt = lineExcerpt(text, r.line, r.column)
    return r
  }
}

/** 取出错行文本并生成一行 ^ 指示。 */
function lineExcerpt(text: string, line: number, column: number): string {
  const lines = text.split('\n')
  const idx = Math.min(line - 1, lines.length - 1)
  const src = (lines[idx] ?? '').slice(0, 120)
  const caretCol = Math.max(0, Math.min(column - 1, src.length))
  return src + '\n' + ' '.repeat(caretCol) + '^'
}

/** 摘要描述解析结果：object/array 带数量，标量带类型。 */
function describeValue(v: unknown): string {
  if (v === null) return 'null'
  if (Array.isArray(v)) return `array（${v.length} 个元素）`
  const t = typeof v
  if (t === 'object') return `object（顶层 ${Object.keys(v as object).length} 个键）`
  if (t === 'string') return `string（${(v as string).length} 个字符）`
  return `${t}：${JSON.stringify(v)}`
}

/** 解析 YAML（js-yaml 默认 schema），失败时从异常消息提取 行:列 定位。 */
function checkYaml(text: string): CheckResult {
  try {
    return { ok: true, value: yamlLoad(text) as unknown }
  } catch (e) {
    const msg = ((e as Error).message || String(e)).replace(/^YAMLException:\s*/, '')
    const r: CheckResult = { ok: false, message: msg }
    // js-yaml 异常消息末尾带 "(行:列)" 标记
    const m = msg.match(/\((\d+):(\d+)\)/)
    if (m) {
      r.line = Number(m[1])
      r.column = Number(m[2])
      r.excerpt = lineExcerpt(text, r.line, r.column)
    }
    return r
  }
}

// ------ 格式化 / 校验页签 ------

const INPUT_KEY = 'devhelper.json.input'
const LEFT_KEY = 'devhelper.json.diffLeft'
const RIGHT_KEY = 'devhelper.json.diffRight'

const input = ref('')
const indent = ref(2)
const asciiOnly = ref(false)
const liveCheck = ref<CheckResult | null>(null)

function loadSaved(key: string): string {
  try {
    return localStorage.getItem(key) || ''
  } catch {
    return ''
  }
}

function save(key: string, value: string) {
  try {
    localStorage.setItem(key, value)
  } catch {
    /* 隐私模式/配额满时忽略 */
  }
}

let checkTimer: ReturnType<typeof setTimeout> | undefined
let saveTimer: ReturnType<typeof setTimeout> | undefined

watch(input, (v) => {
  // 防抖实时校验
  clearTimeout(checkTimer)
  checkTimer = setTimeout(() => {
    liveCheck.value = v.trim() ? checkJson(v) : null
  }, 300)
})

onMounted(() => {
  input.value = loadSaved(INPUT_KEY)
  leftInput.value = loadSaved(LEFT_KEY)
  rightInput.value = loadSaved(RIGHT_KEY)
})

onBeforeUnmount(() => {
  clearTimeout(checkTimer)
  clearTimeout(saveTimer)
  clearTimeout(leftCheckTimer)
  clearTimeout(rightCheckTimer)
  save(INPUT_KEY, input.value)
  save(LEFT_KEY, leftInput.value)
  save(RIGHT_KEY, rightInput.value)
})

function requireText(): boolean {
  if (!input.value.trim()) {
    ElMessage.warning('请先输入内容')
    return false
  }
  return true
}

/** 失败定位提示后缀。 */
function posSuffix(r: CheckResult): string {
  return r.line !== undefined ? `（第 ${r.line} 行 第 ${r.column} 列附近）` : ''
}

function formatJson() {
  if (!requireText()) return
  const r = checkJson(input.value)
  if (!r.ok) {
    ElMessage.error('不是合法 JSON，无法格式化' + posSuffix(r))
    return
  }
  input.value = JSON.stringify(r.value, null, indent.value)
  ElMessage.success(`已按 ${indent.value} 空格缩进格式化`)
}

function minifyJson() {
  if (!requireText()) return
  const r = checkJson(input.value)
  if (!r.ok) {
    ElMessage.error('不是合法 JSON，无法压缩' + posSuffix(r))
    return
  }
  input.value = JSON.stringify(r.value)
  ElMessage.success('已压缩为单行')
}

function validateNow() {
  if (!requireText()) return
  const r = checkJson(input.value)
  liveCheck.value = r
  if (r.ok) ElMessage.success('JSON 合法')
}

/** 非 ASCII 字符转 \uXXXX。 */
function toAsciiEscaped(s: string): string {
  return s.replace(/[\u0080-\uFFFF]/g, (c) => '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0'))
}

function escapeText() {
  if (!requireText()) return
  const escaped = JSON.stringify(input.value)
  input.value = asciiOnly.value ? toAsciiEscaped(escaped) : escaped
  ElMessage.success('已转义为 JSON 字符串字面量')
}

function unescapeText() {
  if (!requireText()) return
  const text = input.value
  // 优先按带引号的 JSON 字符串字面量解析
  try {
    const v: unknown = JSON.parse(text)
    if (typeof v === 'string') {
      input.value = v
      ElMessage.success('已反转义')
      return
    }
    ElMessage.error('输入需为带引号的 JSON 字符串字面量（如 "文本"）')
  } catch {
    // 回退：未带引号的转义文本（如 {\"a\":1}）整体包引号再解析
    try {
      const v: unknown = JSON.parse('"' + text + '"')
      if (typeof v === 'string') {
        input.value = v
        ElMessage.success('已反转义')
        return
      }
    } catch {
      /* 落到统一报错 */
    }
    ElMessage.error('无法反转义：输入需为合法的 JSON 字符串转义文本')
  }
}

async function copyInput() {
  if (!requireText()) return
  try {
    await navigator.clipboard.writeText(input.value)
    ElMessage.success('已复制到剪贴板')
  } catch {
    ElMessage.error('复制失败，请手动选择复制')
  }
}

function clearInput() {
  input.value = ''
  liveCheck.value = null
}

// ------ 对比页签 ------

type DiffType = 'added' | 'removed' | 'changed' | 'type-changed' | 'branch'

/** 差异树节点：branch 为中间容器（本身不是差异），其余为叶子差异。 */
interface DiffNode {
  label: string
  path: string
  type: DiffType
  left?: unknown
  right?: unknown
  children?: DiffNode[]
}

const leftInput = ref('')
const rightInput = ref('')
const leftCheck = ref<CheckResult | null>(null)
const rightCheck = ref<CheckResult | null>(null)
const diffTree = ref<DiffNode[]>([])
const diffRan = ref(false)
const diffFormat = ref<'json' | 'yaml'>('json')

/** 按所选格式解析对比两侧的文档。 */
function parseDoc(text: string, fmt: 'json' | 'yaml'): CheckResult {
  return fmt === 'yaml' ? checkYaml(text) : checkJson(text)
}

let leftCheckTimer: ReturnType<typeof setTimeout> | undefined
let rightCheckTimer: ReturnType<typeof setTimeout> | undefined

watch(leftInput, (v) => {
  clearTimeout(leftCheckTimer)
  leftCheckTimer = setTimeout(() => {
    leftCheck.value = v.trim() ? parseDoc(v, diffFormat.value) : null
  }, 300)
})

watch(rightInput, (v) => {
  clearTimeout(rightCheckTimer)
  rightCheckTimer = setTimeout(() => {
    rightCheck.value = v.trim() ? parseDoc(v, diffFormat.value) : null
  }, 300)
})

// 切换格式立即重新校验两侧
watch(diffFormat, () => {
  leftCheck.value = leftInput.value.trim() ? parseDoc(leftInput.value, diffFormat.value) : null
  rightCheck.value = rightInput.value.trim() ? parseDoc(rightInput.value, diffFormat.value) : null
})

// 输入内容本地持久化，切走再回来不丢（放在全部输入声明之后）
watch([input, leftInput, rightInput], () => {
  clearTimeout(saveTimer)
  saveTimer = setTimeout(() => {
    save(INPUT_KEY, input.value)
    save(LEFT_KEY, leftInput.value)
    save(RIGHT_KEY, rightInput.value)
  }, 500)
})

const leftStateText = computed(() => {
  if (!leftInput.value.trim()) return ''
  const c = leftCheck.value
  if (!c) return '校验中…'
  return c.ok ? '✓ 合法' : '✗ 非法'
})

const rightStateText = computed(() => {
  if (!rightInput.value.trim()) return ''
  const c = rightCheck.value
  if (!c) return '校验中…'
  return c.ok ? '✓ 合法' : '✗ 非法'
})

/** 值的分类：null / array / object / string / number / boolean。 */
function kindOf(v: unknown): string {
  if (v === null) return 'null'
  if (Array.isArray(v)) return 'array'
  return typeof v
}

function typeName(v: unknown): string {
  return kindOf(v)
}

function joinPath(path: string, seg: string): string {
  return path ? (/^\[\d+\]$/.test(seg) ? path + seg : path + '.' + seg) : seg
}

/**
 * 递归对比：对象按键集合（键序无关），数组按索引逐元素，
 * 标量不等记修改，类型不同记类型变更。相等返回 null。
 */
function diffValue(path: string, label: string, left: unknown, right: unknown): DiffNode | null {
  const lt = kindOf(left)
  const rt = kindOf(right)
  if (lt !== rt) return { label, path, type: 'type-changed', left, right }
  if (lt !== 'object' && lt !== 'array') {
    return left === right ? null : { label, path, type: 'changed', left, right }
  }
  const children: DiffNode[] = []
  if (lt === 'object') {
    const l = left as Record<string, unknown>
    const r = right as Record<string, unknown>
    const keys = new Set([...Object.keys(l), ...Object.keys(r)])
    for (const k of keys) {
      const hasL = k in l
      const hasR = k in r
      if (hasL && !hasR) children.push({ label: k, path: joinPath(path, k), type: 'removed', left: l[k] })
      else if (!hasL && hasR) children.push({ label: k, path: joinPath(path, k), type: 'added', right: r[k] })
      else {
        const d = diffValue(joinPath(path, k), k, l[k], r[k])
        if (d) children.push(d)
      }
    }
  } else {
    const l = left as unknown[]
    const r = right as unknown[]
    const n = Math.max(l.length, r.length)
    for (let i = 0; i < n; i++) {
      const seg = `[${i}]`
      if (i >= r.length) children.push({ label: seg, path: joinPath(path, seg), type: 'removed', left: l[i] })
      else if (i >= l.length) children.push({ label: seg, path: joinPath(path, seg), type: 'added', right: r[i] })
      else {
        const d = diffValue(joinPath(path, seg), seg, l[i], r[i])
        if (d) children.push(d)
      }
    }
  }
  return children.length ? { label, path, type: 'branch', children } : null
}

function runDiff() {
  const fmtName = diffFormat.value.toUpperCase()
  if (!leftInput.value.trim() || !rightInput.value.trim()) {
    ElMessage.warning(`左右两侧都需要输入 ${fmtName} 内容`)
    return
  }
  const l = parseDoc(leftInput.value, diffFormat.value)
  const r = parseDoc(rightInput.value, diffFormat.value)
  leftCheck.value = l
  rightCheck.value = r
  if (!l.ok) {
    ElMessage.error(`左侧不是合法 ${fmtName}` + posSuffix(l))
    return
  }
  if (!r.ok) {
    ElMessage.error(`右侧不是合法 ${fmtName}` + posSuffix(r))
    return
  }
  const root = diffValue('', '(根)', l.value, r.value)
  diffTree.value = root ? (root.type === 'branch' ? root.children || [] : [root]) : []
  diffRan.value = true
  if (diffTree.value.length === 0) ElMessage.success(`两份 ${fmtName} 文档语义完全一致`)
}

function swapSides() {
  const lt = leftInput.value
  leftInput.value = rightInput.value
  rightInput.value = lt
  // 立即换位校验状态，避免防抖窗口内指示错位
  const lc = leftCheck.value
  leftCheck.value = rightCheck.value
  rightCheck.value = lc
}

function clearDiff() {
  leftInput.value = ''
  rightInput.value = ''
  leftCheck.value = null
  rightCheck.value = null
  diffRan.value = false
  diffTree.value = []
}

// 差异统计（只数叶子）
const leaves = computed<DiffNode[]>(() => {
  const out: DiffNode[] = []
  const walk = (nodes: DiffNode[]) =>
    nodes.forEach((n) => (n.type === 'branch' && n.children ? walk(n.children) : out.push(n)))
  walk(diffTree.value)
  return out
})
const leafCount = computed(() => leaves.value.length)
const addedCount = computed(() => leaves.value.filter((n) => n.type === 'added').length)
const removedCount = computed(() => leaves.value.filter((n) => n.type === 'removed').length)
const changedCount = computed(() => leaves.value.filter((n) => n.type === 'changed').length)
const typeChangedCount = computed(() => leaves.value.filter((n) => n.type === 'type-changed').length)

function tagType(t: DiffType): 'success' | 'danger' | 'warning' | 'info' {
  switch (t) {
    case 'added':
      return 'success'
    case 'removed':
      return 'danger'
    case 'changed':
      return 'warning'
    default:
      return 'info'
  }
}

function tagLabel(t: DiffType): string {
  switch (t) {
    case 'added':
      return '新增'
    case 'removed':
      return '删除'
    case 'changed':
      return '修改'
    case 'type-changed':
      return '类型'
    default:
      return ''
  }
}

/** 值预览：单行 JSON，超长截断。 */
function preview(v: unknown): string {
  const s = JSON.stringify(v) ?? String(v)
  return s.length > 80 ? s.slice(0, 80) + '…' : s
}
</script>

<style scoped>
.json-layout {
  min-height: 100vh;
  background: #f5f7fa;
}
.json-header {
  background: #1f2d3d;
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.back-btn {
  color: #cfd8e3;
}
.logo {
  font-size: 18px;
  font-weight: 600;
}
.sub {
  color: #90a3b8;
  font-size: 12px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 10px;
}
.hint {
  color: #909399;
  font-size: 12px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.opt-label {
  font-size: 12px;
  color: #606266;
}
.spacer {
  flex: 1;
}
.mono :deep(textarea) {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 13px;
}
.editor {
  width: 100%;
}
/* 校验结果条 */
.validate-box {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 4px;
  font-size: 13px;
  line-height: 1.6;
}
.validate-box.is-ok {
  color: #67c23a;
  background: #f0f9eb;
  border: 1px solid #e1f3d8;
}
.validate-box.is-error {
  color: #f56c6c;
  background: #fef0f0;
  border: 1px solid #fde2e2;
}
.pos {
  font-weight: 600;
}
.excerpt {
  margin: 6px 0 0;
  padding: 6px 8px;
  background: #fff;
  border-radius: 3px;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
  color: #c45656;
  white-space: pre;
  overflow-x: auto;
}
/* 对比页签 */
.diff-editors {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.pane-head {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  color: #303133;
  margin-bottom: 4px;
}
.pane-state {
  font-size: 12px;
  color: #67c23a;
}
.pane-state.bad {
  color: #f56c6c;
}
.diff-summary {
  margin: 14px 0 8px;
  font-size: 13px;
  color: #303133;
}
.diff-tree {
  border: 1px solid #ebeef5;
  border-radius: 4px;
  padding: 6px;
  max-height: 480px;
  overflow: auto;
  background: #fff;
}
.diff-tree :deep(.el-tree-node__content) {
  height: 28px;
}
.diff-branch {
  font-size: 13px;
  color: #909399;
}
.diff-node {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  min-width: 0;
}
.diff-tag {
  flex: none;
}
.diff-path {
  font-family: Consolas, 'Courier New', monospace;
  color: #303133;
}
.diff-values {
  color: #606266;
  word-break: break-all;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
}
.arrow {
  color: #909399;
  margin: 0 2px;
}
.old-value {
  color: #f56c6c;
  text-decoration: line-through;
}
.new-value {
  color: #67c23a;
}
/* 汇总行着色与叶子类型一致 */
.diff-summary .d-added,
.diff-node.d-added .diff-path {
  color: #67c23a;
}
.diff-summary .d-removed,
.diff-node.d-removed .diff-path {
  color: #f56c6c;
}
.diff-summary .d-changed,
.diff-node.d-changed .diff-path {
  color: #e6a23c;
}
.diff-summary .d-type-changed,
.diff-node.d-type-changed .diff-path {
  color: #9254de;
}
</style>

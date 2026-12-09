<template>
  <el-container class="layout">
    <el-header class="header">
      <div class="brand">
        <el-button :icon="Back" circle plain size="small" title="返回模块首页" @click="goHome" />
        <span class="logo">DevHelper · 任务调度</span>
        <span class="sub">XXL-Job 2.3.0 兼容 · 手动调度中心</span>
      </div>
      <div class="tools">
        <el-switch v-model="autoRefresh" active-text="自动刷新(5s)" />
        <el-button :icon="Refresh" circle title="立即刷新" @click="refreshAll()" />
      </div>
    </el-header>

    <el-main>
      <el-alert
        v-if="status && !status.enabled"
        type="error"
        :closable="false"
        title="JOB 模块已禁用（devhelper.job.enabled=false），执行器注册与触发均不可用"
        class="warn"
      />
      <el-alert
        v-else
        type="info"
        :closable="false"
        class="warn"
        title="执行器接入：应用引入官方 xxl-job-core:2.3.0，把 xxl.job.admin.addresses 指向本服务(http://localhost:8761，兼容 /xxl-job-admin 前缀)，30s 内自动注册。纯内存：执行器列表与触发记录重启后清空。"
      />

      <el-row :gutter="12" class="stat-row" v-if="status">
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">在线应用</div>
            <div class="stat-value-sm">{{ status.appCount }}</div>
          </el-card>
        </el-col>
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">在线地址</div>
            <div class="stat-value-sm">{{ status.addressCount }}</div>
            <div class="stat-attr">心跳 30s 一次，90s 无心跳判死</div>
          </el-card>
        </el-col>
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">今日触发</div>
            <div class="stat-value-sm">{{ status.todayTriggers }}</div>
          </el-card>
        </el-col>
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">成功 / 失败（今日）</div>
            <div class="stat-value-sm">
              <span class="ok">{{ status.todaySuccess }}</span>
              <span class="stat-attr"> / </span>
              <span class="bad">{{ status.todayFailed }}</span>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <div class="toolbar">
        <el-input
          v-model="filter"
          placeholder="实时筛选 应用 / JobHandler"
          clearable
          style="width: 300px"
          :prefix-icon="Search"
        />
        <el-button type="primary" :icon="Plus" :disabled="!jobEnabled" @click="openTrigger()">触发任务</el-button>
        <span class="hint">手动触发走与官方调度中心相同的 /run 协议，执行结果与日志实时回传</span>
      </div>

      <!-- registered executors -->
      <el-table :data="filteredApps" v-loading="loading" row-key="appname" stripe>
        <el-table-column label="应用 (appname)" min-width="180">
          <template #default="{ row }"><b>{{ row.appname }}</b></template>
        </el-table-column>
        <el-table-column label="执行器地址" min-width="360">
          <template #default="{ row }">
            <el-tag
              v-for="a in row.addresses"
              :key="a.address"
              size="small"
              class="ml4"
              :type="a.alive ? 'success' : 'danger'"
              effect="plain"
            >
              {{ a.address }}
            </el-tag>
            <span v-if="!row.addresses.length" class="dim">无地址（等待心跳）</span>
          </template>
        </el-table-column>
        <el-table-column label="最后心跳" width="180">
          <template #default="{ row }">
            <span v-if="row.addresses.length">{{ fmtTime(Math.max(...row.addresses.map((a) => a.lastHeartbeat))) }}</span>
            <span v-else class="dim">-</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" plain :disabled="!aliveAddresses(row).length" @click="openTrigger(row)">
              触发
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <!-- trigger history -->
      <h3 class="section-title">触发记录</h3>
      <el-table :data="filteredLogs" row-key="logId" stripe>
        <el-table-column label="logId" width="80" prop="logId" />
        <el-table-column label="触发时间" width="175">
          <template #default="{ row }">{{ fmtTime(row.triggerTime) }}</template>
        </el-table-column>
        <el-table-column label="应用" min-width="130" prop="appname" show-overflow-tooltip />
        <el-table-column label="JobHandler" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.executorHandler }}
            <el-tag v-if="row.glueType === 'GLUE_GROOVY'" size="small" effect="plain" class="ml4">GLUE</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="参数" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="msgbody nowrap" :class="{ dim: !row.executorParams }">{{ row.executorParams || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="调度" width="95">
          <template #default="{ row }">
            <el-tag size="small" :type="row.triggerCode === 200 ? 'success' : 'danger'" effect="plain">
              {{ row.triggerCode === 200 ? 'OK' : 'FAIL' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="执行结果" width="105">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="结果信息" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="msgbody nowrap" :class="{ dim: !row.handleMsg && !row.triggerMsg }">
              {{ row.handleMsg || row.triggerMsg || '-' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openLog(row)">日志</el-button>
            <el-popconfirm
              v-if="row.status === 'running'"
              title="向执行器发送 kill 指令，中断该任务？"
              confirm-button-text="终止"
              cancel-button-text="取消"
              width="260"
              @confirm="doKill(row)"
            >
              <template #reference>
                <el-button size="small" type="danger" plain class="ml4">终止</el-button>
              </template>
            </el-popconfirm>
            <el-button size="small" type="primary" plain :class="{ ml4: row.status === 'running' }" @click="openTrigger(undefined, row)">
              重试
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-main>

    <!-- trigger dialog -->
    <el-dialog v-model="triggerVisible" title="手动触发任务" width="720px" :close-on-click-modal="false">
      <el-form :model="triggerForm" label-width="110px">
        <el-form-item label="任务类型">
          <el-radio-group v-model="triggerForm.mode">
            <el-radio-button label="BEAN">BEAN（JobHandler）</el-radio-button>
            <el-radio-button label="GLUE_GROOVY">Groovy 脚本</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <template v-if="triggerForm.mode === 'GLUE_GROOVY'">
          <el-form-item label="执行位置">
            <el-radio-group v-model="triggerForm.local">
              <el-radio-button :label="true">本地执行（无需执行器）</el-radio-button>
              <el-radio-button :label="false">远程执行器（GLUE 透传）</el-radio-button>
            </el-radio-group>
            <div class="hint form-hint">
              本地：脚本在 DevHelper 进程内运行，绑定 cli（按服务名直调注册服务）/ params / log()。
              远程：脚本按 xxl-job GLUE_GROOVY 协议透传给在线执行器（源码为继承 IJobHandler 的类），DevHelper 自动注入
              DevCli 助手（DevCli.get/post/put/delete/apps 直调注册服务，执行器需能访问本服务的 public-url）。
            </div>
          </el-form-item>
          <el-form-item v-if="!triggerForm.local" label="应用" required>
            <el-select v-model="triggerForm.appname" placeholder="选择已注册应用" style="width: 100%">
              <el-option v-for="a in apps" :key="a.appname" :label="a.appname" :value="a.appname" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="!triggerForm.local" label="执行器地址">
            <el-select v-model="triggerForm.address" style="width: 100%">
              <el-option label="自动（多地址轮询）" value="" />
              <el-option v-for="a in selectedAppAlive" :key="a.address" :label="a.address" :value="a.address" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="glueHistory.length" label="历史脚本">
            <el-select :model-value="''" placeholder="载入最近提交过的脚本" style="width: 100%" @change="onGlueSelect">
              <el-option
                v-for="(g, i) in glueHistory"
                :key="g.time"
                :label="`${fmtShort(g.time)} · ${g.local ? '本地' : '远程'} · ${g.name}`"
                :value="i"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="Groovy 源码" required>
            <el-input
              v-model="triggerForm.glueSource"
              type="textarea"
              :rows="14"
              class="mono"
              placeholder="输入 Groovy 脚本源码"
            />
            <div class="hint form-hint">
              <el-button size="small" text type="primary" @click="insertSampleScript">插入示例脚本</el-button>
            </div>
          </el-form-item>
        </template>

        <template v-else>
          <el-form-item label="应用" required>
            <el-select v-model="triggerForm.appname" placeholder="选择已注册应用" style="width: 100%" @change="onAppChange">
              <el-option v-for="a in apps" :key="a.appname" :label="a.appname" :value="a.appname" />
            </el-select>
          </el-form-item>
          <el-form-item label="执行器地址">
            <el-select v-model="triggerForm.address" style="width: 100%">
              <el-option label="自动（多地址轮询）" value="" />
              <el-option v-for="a in selectedAppAlive" :key="a.address" :label="a.address" :value="a.address" />
            </el-select>
          </el-form-item>
          <el-form-item label="JobHandler" required>
            <el-autocomplete
              v-model="triggerForm.executorHandler"
              :fetch-suggestions="queryHandlers"
              placeholder="如 demoJobHandler（输入联想历史记录）"
              style="width: 100%"
              clearable
            />
          </el-form-item>
        </template>

        <el-form-item label="任务参数">
          <el-input
            v-model="triggerForm.executorParams"
            type="textarea"
            :rows="3"
            placeholder="传给 handler 的参数（BEAN 内用 XxlJobHelper.getJobParam() 读取；Groovy 内用 params 变量读取）"
          />
        </el-form-item>
        <el-form-item label="阻塞策略">
          <el-select v-model="triggerForm.blockStrategy" style="width: 100%">
            <el-option label="SERIAL_EXECUTION（单机串行）" value="SERIAL_EXECUTION" />
            <el-option label="DISCARD_LATER（丢弃后续调度）" value="DISCARD_LATER" />
            <el-option label="COVER_EARLY（覆盖之前调度）" value="COVER_EARLY" />
          </el-select>
        </el-form-item>
        <el-form-item label="超时秒数">
          <el-input-number v-model="triggerForm.timeoutSeconds" :min="0" controls-position="right" />
          <span class="hint ml8">0 = 不限超时</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="triggerVisible = false">取消</el-button>
        <el-button type="primary" :loading="triggering" @click="doTrigger">触发</el-button>
      </template>
    </el-dialog>

    <!-- execution log dialog -->
    <el-dialog v-model="logVisible" :title="`执行日志 - logId ${logId}`" width="900px" @closed="stopLogPoll">
      <div class="log-box" ref="logBox">{{ logContent || '（暂无日志）' }}</div>
      <div class="log-tools">
        <span class="hint">
          行 {{ logMeta.fromLineNum }} ~ {{ logMeta.toLineNum }}
          <template v-if="logMeta.ended"> · 已结束</template>
          <template v-else> · 滚动加载中</template>
          <template v-if="logMeta.handleCode > 0"> · 执行码 {{ logMeta.handleCode }} {{ logMeta.handleMsg }}</template>
        </span>
        <el-button size="small" :disabled="logMeta.ended" @click="loadLog(logMeta.toLineNum + 1, true)">加载更多</el-button>
      </div>
    </el-dialog>
  </el-container>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { Back, Plus, Refresh, Search } from '@element-plus/icons-vue'
import {
  api,
  type JobAppJson,
  type JobLogJson,
  type JobLogStatus,
  type JobStatusJson,
} from './types'

const jobEnabled = ref(true)
const status = ref<JobStatusJson | null>(null)
const apps = ref<JobAppJson[]>([])
const logs = ref<JobLogJson[]>([])
const loading = ref(false)
const autoRefresh = ref(true)
const filter = ref('')
let timer: ReturnType<typeof setInterval> | undefined

/** 实时筛选：匹配 appname 或该应用地址，或 handler 名 / logId */
const filteredApps = computed(() => {
  const f = filter.value.trim().toLowerCase()
  if (!f) return apps.value
  return apps.value.filter(
    (a) =>
      a.appname.toLowerCase().includes(f) ||
      a.addresses.some((x) => x.address.toLowerCase().includes(f)),
  )
})

const filteredLogs = computed(() => {
  const f = filter.value.trim().toLowerCase()
  if (!f) return logs.value
  return logs.value.filter(
    (l) =>
      l.appname.toLowerCase().includes(f) ||
      l.executorHandler.toLowerCase().includes(f) ||
      String(l.logId) === f,
  )
})

async function refreshAll() {
  loading.value = true
  try {
    status.value = await api.jobStatus()
    jobEnabled.value = !!status.value.enabled
    if (jobEnabled.value) {
      apps.value = await api.jobApps()
      logs.value = await api.jobLogs(200)
    }
  } catch (e) {
    ElNotification.error({ title: '加载失败', message: (e as Error).message })
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  refreshAll()
  timer = setInterval(() => {
    if (autoRefresh.value && !logVisible.value) refreshAll()
  }, 5000)
})
onBeforeUnmount(() => {
  clearInterval(timer)
  stopLogPoll()
})

function goHome() {
  location.hash = '#/'
}

// ------------------------------------------------------------ helpers

function fmtTime(ms: number): string {
  return ms ? new Date(ms).toLocaleString('zh-CN', { hour12: false }) : '-'
}

function fmtShort(ms: number): string {
  const d = new Date(ms)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function aliveAddresses(app: JobAppJson) {
  return app.addresses.filter((a) => a.alive)
}

function statusTag(s: JobLogStatus): 'success' | 'warning' | 'danger' {
  if (s === 'success') return 'success'
  if (s === 'running') return 'warning'
  return 'danger'
}

function statusText(s: JobLogStatus): string {
  if (s === 'success') return '成功'
  if (s === 'running') return '运行中'
  if (s === 'trigger-failed') return '调度失败'
  return '失败'
}

// ------------------------------------------------------------ trigger dialog

const triggerVisible = ref(false)
const triggering = ref(false)
const triggerForm = reactive({
  mode: 'BEAN' as 'BEAN' | 'GLUE_GROOVY',
  /** GLUE_GROOVY 执行位置：true = 服务端进程内本地执行 */
  local: true,
  appname: '',
  address: '',
  executorHandler: '',
  executorParams: '',
  blockStrategy: 'SERIAL_EXECUTION',
  timeoutSeconds: 0,
  glueSource: '',
})

const selectedAppAlive = computed(() => {
  const app = apps.value.find((a) => a.appname === triggerForm.appname)
  return app ? aliveAddresses(app) : []
})

const HISTORY_KEY = 'devhelper.job.handlerHistory'

function loadHistory(): Record<string, string[]> {
  try {
    return JSON.parse(localStorage.getItem(HISTORY_KEY) || '{}')
  } catch {
    return {}
  }
}

function rememberHandler(app: string, handler: string) {
  if (!app || !handler) return
  const h = loadHistory()
  const list = (h[app] || []).filter((x) => x !== handler)
  list.unshift(handler)
  h[app] = list.slice(0, 8)
  localStorage.setItem(HISTORY_KEY, JSON.stringify(h))
}

function queryHandlers(query: string, cb: (arr: { value: string }[]) => void) {
  // 历史联想：优先当前应用，其次全部应用
  const seen = new Set<string>()
  const h = loadHistory()
  for (const v of h[triggerForm.appname] || []) seen.add(v)
  for (const list of Object.values(h)) for (const v of list) seen.add(v)
  const f = query.trim().toLowerCase()
  cb(
    [...seen]
      .filter((v) => !f || v.toLowerCase().includes(f))
      .slice(0, 10)
      .map((v) => ({ value: v })),
  )
}

// ------------------------------------------------------------ glue history

interface GlueEntry {
  time: number
  name: string
  local: boolean
  source: string
}

const GLUE_KEY = 'devhelper.job.glueHistory'
const glueHistory = ref<GlueEntry[]>([])

function loadGlueHistory(): GlueEntry[] {
  try {
    const arr = JSON.parse(localStorage.getItem(GLUE_KEY) || '[]')
    return Array.isArray(arr) ? arr : []
  } catch {
    return []
  }
}

function rememberGlue(local: boolean, source: string) {
  const src = source.trim()
  if (!src) return
  const name = (src.split('\n').find((l) => l.trim() && !l.trim().startsWith('//')) || src.split('\n')[0])
    .trim()
    .slice(0, 40)
  const list = loadGlueHistory().filter((g) => g.source !== src)
  list.unshift({ time: Date.now(), name: name || '脚本', local, source: src })
  localStorage.setItem(GLUE_KEY, JSON.stringify(list.slice(0, 10)))
  glueHistory.value = loadGlueHistory()
}

function onGlueSelect(idx: number | '' | string) {
  if (idx === '' || typeof idx === 'string') return
  const g = glueHistory.value[idx]
  if (!g) return
  triggerForm.glueSource = g.source
  triggerForm.local = g.local
}

const LOCAL_SAMPLE = [
  '// 本地 Groovy 任务：运行在 DevHelper 进程内',
  '// 绑定变量：cli（按服务名直调注册服务）、params（任务参数字符串）、log()',
  'def r = cli.get("USER-SERVICE", "/api/users/1")',
  'log("status=" + r.status)',
  'if (r.ok) {',
  '  def data = r.json()',
  '  log("data=" + data)',
  '} else {',
  '  log("call failed: " + r.body)',
  '}',
].join('\n')

const REMOTE_SAMPLE = [
  '// 远程 GLUE_GROOVY：源码为继承 IJobHandler 的类（xxl-job 2.3.0 无参 execute 新 API）',
  '// DevHelper 自动在源码尾部注入 DevCli 助手：按服务名直调注册服务',
  'import com.xxl.job.core.context.XxlJobHelper;',
  'import com.xxl.job.core.handler.IJobHandler;',
  '',
  'class DemoGlueJobHandler extends IJobHandler {',
  '  @Override',
  '  public void execute() throws Exception {',
  '    def r = DevCli.get("USER-SERVICE", "/api/users/1")',
  '    XxlJobHelper.log("status=" + r.status + " ok=" + r.ok)',
  '    XxlJobHelper.log("body=" + r.body)',
  '    def data = r.json()',
  '    XxlJobHelper.log("parsed=" + data)',
  '  }',
  '}',
].join('\n')

function insertSampleScript() {
  triggerForm.glueSource = triggerForm.local ? LOCAL_SAMPLE : REMOTE_SAMPLE
}

/** fromLog=undefined：工具栏/应用行入口；fromLog 提供时回填该记录参数（重试） */
function openTrigger(app?: JobAppJson, fromLog?: JobLogJson) {
  glueHistory.value = loadGlueHistory()
  if (fromLog) {
    triggerForm.mode = fromLog.glueType === 'GLUE_GROOVY' ? 'GLUE_GROOVY' : 'BEAN'
    triggerForm.local = fromLog.address === 'local'
    triggerForm.appname = fromLog.appname === 'devhelper-local' ? '' : fromLog.appname
    triggerForm.address = ''
    triggerForm.executorHandler = fromLog.executorHandler
    triggerForm.executorParams = fromLog.executorParams
    triggerForm.blockStrategy = fromLog.blockStrategy || 'SERIAL_EXECUTION'
    triggerForm.timeoutSeconds = fromLog.executorTimeout
    triggerForm.glueSource = ''
    if (triggerForm.mode === 'GLUE_GROOVY' && triggerForm.local) {
      // 本地任务的源码随 log-detail 回传，取回用于重试
      api
        .jobLogDetail(fromLog.logId)
        .then((d) => {
          if (d.glueSource) triggerForm.glueSource = d.glueSource
        })
        .catch(() => undefined)
    }
  } else {
    if (app) {
      triggerForm.appname = app.appname
    } else if (!triggerForm.appname && apps.value.length) {
      triggerForm.appname = apps.value[0].appname
    }
    triggerForm.address = ''
    if (!fromLog && !triggerForm.executorHandler) {
      const h = loadHistory()[triggerForm.appname]
      if (h && h.length) triggerForm.executorHandler = h[0]
    }
  }
  triggerVisible.value = true
}

function onAppChange() {
  triggerForm.address = ''
  const h = loadHistory()[triggerForm.appname]
  if (h && h.length) triggerForm.executorHandler = h[0]
}

async function doTrigger() {
  const isGlue = triggerForm.mode === 'GLUE_GROOVY'
  if (isGlue && !triggerForm.glueSource.trim()) {
    ElMessage.warning('Groovy 源码不能为空')
    return
  }
  if (!isGlue && !triggerForm.executorHandler.trim()) {
    ElMessage.warning('JobHandler 不能为空')
    return
  }
  if (!isGlue && !triggerForm.local && !triggerForm.appname) {
    ElMessage.warning('远程 GLUE 执行需要选择应用')
    return
  }
  if (!isGlue && !triggerForm.appname) {
    ElMessage.warning('请选择应用')
    return
  }
  triggering.value = true
  try {
    let r: JobLogJson
    if (isGlue) {
      r = await api.jobTrigger({
        glueType: 'GLUE_GROOVY',
        glueSource: triggerForm.glueSource,
        local: triggerForm.local,
        appname: triggerForm.local ? undefined : triggerForm.appname,
        address: triggerForm.local ? undefined : triggerForm.address || undefined,
        executorParams: triggerForm.executorParams,
        timeoutSeconds: triggerForm.timeoutSeconds,
      })
      rememberGlue(triggerForm.local, triggerForm.glueSource)
    } else {
      r = await api.jobTrigger({
        appname: triggerForm.appname,
        address: triggerForm.address || undefined,
        executorHandler: triggerForm.executorHandler.trim(),
        executorParams: triggerForm.executorParams,
        blockStrategy: triggerForm.blockStrategy,
        timeoutSeconds: triggerForm.timeoutSeconds,
      })
      rememberHandler(r.appname, r.executorHandler)
    }
    if (r.triggerCode === 200) {
      ElMessage.success(`已触发 logId=${r.logId} → ${r.address}，等待执行回调`)
    } else {
      ElMessage.error(`调度失败：${r.triggerMsg || 'code ' + r.triggerCode}`)
    }
    triggerVisible.value = false
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    triggering.value = false
  }
}

async function doKill(row: JobLogJson) {
  try {
    const r = await api.jobKill(row.logId)
    if (r.killed) {
      ElMessage.success(`logId=${row.logId} 已发送终止指令`)
    } else {
      ElMessage.error(`终止失败：${r.msg || 'unknown'}`)
    }
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// ------------------------------------------------------------ log dialog

const logVisible = ref(false)
const logId = ref(0)
const logContent = ref('')
const logBox = ref<HTMLElement | undefined>()
const logMeta = reactive({ fromLineNum: 1, toLineNum: 0, ended: false, handleCode: 0, handleMsg: '' })
let logTimer: ReturnType<typeof setInterval> | undefined

function openLog(row: JobLogJson) {
  logId.value = row.logId
  logContent.value = ''
  logMeta.fromLineNum = 1
  logMeta.toLineNum = 0
  logMeta.ended = false
  logMeta.handleCode = 0
  logMeta.handleMsg = ''
  logVisible.value = true
  loadLog(1, false)
  startLogPoll()
}

function startLogPoll() {
  stopLogPoll()
  // 日志打开期间 2s 轮询滚动追加，暂停主列表自动刷新避免抢焦点
  logTimer = setInterval(() => {
    if (!logMeta.ended) loadLog(logMeta.toLineNum + 1, true)
  }, 2000)
}

function stopLogPoll() {
  if (logTimer) {
    clearInterval(logTimer)
    logTimer = undefined
  }
}

async function loadLog(fromLineNum: number, append: boolean) {
  try {
    const d = await api.jobLogDetail(logId.value, fromLineNum)
    logContent.value = append ? logContent.value + d.logContent : d.logContent
    logMeta.toLineNum = d.toLineNum
    logMeta.ended = d.ended
    logMeta.handleCode = d.handleCode
    logMeta.handleMsg = d.handleMsg || ''
    await nextTick()
    if (logBox.value) logBox.value.scrollTop = logBox.value.scrollHeight
  } catch (e) {
    stopLogPoll()
    ElMessage.error((e as Error).message)
  }
}
</script>

<style scoped>
.layout {
  min-height: 100vh;
  background: #f5f7fa;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #1f2d3d;
  color: #fff;
}
.brand {
  display: flex;
  align-items: center;
  gap: 12px;
}
.logo {
  font-size: 17px;
  font-weight: 700;
}
.sub {
  font-size: 12px;
  color: #b4c0d0;
}
.tools {
  display: flex;
  align-items: center;
  gap: 12px;
}
.stat-row {
  margin-bottom: 12px;
}
.stat-label {
  font-size: 12px;
  color: #909399;
}
.stat-value-sm {
  font-size: 18px;
  font-weight: 600;
  margin-top: 4px;
}
.stat-attr {
  font-size: 12px;
  color: #909399;
  font-weight: 400;
}
.ok {
  color: #67c23a;
}
.bad {
  color: #f56c6c;
}
.warn {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.hint {
  color: #909399;
  font-size: 12px;
}
.section-title {
  margin: 24px 0 12px;
}
.dim {
  color: #909399;
}
.ml4 {
  margin: 2px 4px 2px 0;
}
.ml8 {
  margin-left: 8px;
}
.msgbody {
  word-break: break-all;
  font-family: Consolas, monospace;
  font-size: 12px;
}
.nowrap {
  white-space: nowrap;
}
.mono :deep(textarea) {
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
  line-height: 1.5;
}
.form-hint {
  margin-top: 6px;
  line-height: 1.5;
}
.log-box {
  background: #1e1e1e;
  color: #d4d4d4;
  font-family: Consolas, monospace;
  font-size: 12px;
  line-height: 1.6;
  padding: 12px;
  border-radius: 4px;
  max-height: 480px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}
.log-tools {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 10px;
}
</style>

<template>
  <el-container class="es-layout">
    <el-header class="es-header">
      <div class="header-left">
        <el-button text class="back-btn" @click="goHome">
          <el-icon><Back /></el-icon> 模块首页
        </el-button>
        <span class="logo">ES 服务端</span>
        <span class="sub">Elasticsearch 5.6 兼容 · rest-high-level-client 连 http://127.0.0.1:{{ status.httpPort }}</span>
      </div>
      <div class="header-right">
        <span class="hint">自动刷新(10s)</span>
        <el-switch v-model="autoRefresh" />
        <el-button :icon="Refresh" circle @click="refreshAll" />
      </div>
    </el-header>

    <el-main>
      <el-alert v-if="status.started === false" type="error" :closable="false" class="down-alert"
        title="ES 模块未启动（devhelper.es.enabled=false 或端口占用）" />

      <el-tabs v-model="tab">
        <!-- ================= 索引 ================= -->
        <el-tab-pane label="索引" name="indices">
          <div class="toolbar">
            <el-input v-model="indexFilter" placeholder="按名称过滤" clearable class="filter-input" />
            <el-button type="primary" @click="openCreateIndex">新建索引</el-button>
          </div>
          <el-table :data="filteredIndices" size="small" border>
            <el-table-column prop="name" label="索引名" min-width="200" />
            <el-table-column prop="docCount" label="文档数" width="100" />
            <el-table-column label="类型" width="120">
              <template #default="{ row }">{{ row.types.length ? row.types.join(', ') : '(动态)' }}</template>
            </el-table-column>
            <el-table-column label="创建时间" width="170">
              <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button size="small" @click="browse(row.name)">文档</el-button>
                <el-button size="small" @click="debug(row.name)">DSL</el-button>
                <el-popconfirm title="确认删除该索引及其全部文档？" @confirm="removeIndex(row.name)">
                  <template #reference>
                    <el-button size="small" type="danger">删除</el-button>
                  </template>
                </el-popconfirm>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- ================= 文档 ================= -->
        <el-tab-pane label="文档" name="docs">
          <div class="toolbar">
            <el-select v-model="docIndex" placeholder="选择索引" class="filter-input" @change="loadDocs">
              <el-option v-for="i in indices" :key="i.name" :label="i.name" :value="i.name" />
            </el-select>
            <el-button type="primary" :disabled="!docIndex" @click="openEditDoc(null)">新增文档</el-button>
            <span v-if="docIndex" class="hint">共 {{ docsPage.total }} 条</span>
          </div>
          <el-table :data="docsPage.docs" size="small" border>
            <el-table-column prop="_id" label="_id" width="160" />
            <el-table-column v-for="col in docColumns" :key="col" :label="col" min-width="140"
              show-overflow-tooltip>
              <template #default="{ row }">{{ cellPreview(row._source ? row._source[col] : '') }}</template>
            </el-table-column>
            <el-table-column prop="_version" label="_version" width="80" />
            <el-table-column label="操作" width="210" fixed="right">
              <template #default="{ row }">
                <el-button size="small" @click="openDocDetail(row)">详情</el-button>
                <el-button size="small" @click="openEditDoc(row)">编辑</el-button>
                <el-popconfirm title="确认删除该文档？" @confirm="removeDoc(row._id)">
                  <template #reference>
                    <el-button size="small" type="danger">删除</el-button>
                  </template>
                </el-popconfirm>
              </template>
            </el-table-column>
          </el-table>
          <el-pagination v-if="docIndex" class="pager" background layout="prev, pager, next, jumper"
            :total="docsPage.total" :page-size="pageSize" :current-page="docFrom + 1"
            @current-change="(p: number) => { docFrom = (p - 1) * pageSize; loadDocs() }" />
        </el-tab-pane>

        <!-- ================= DSL 调试 ================= -->
        <el-tab-pane label="DSL 调试" name="dsl">
          <div class="toolbar">
            <el-select v-model="dslIndex" placeholder="选择索引" class="filter-input">
              <el-option v-for="i in indices" :key="i.name" :label="i.name" :value="i.name" />
            </el-select>
            <el-button type="primary" :disabled="!dslIndex" @click="runDsl" :loading="dslLoading">执行查询</el-button>
            <span class="hint">支持 bool / term / terms / match / match_phrase / range / exists / ids 等 + sort / from / size / aggregations</span>
          </div>
          <el-input v-model="dslBody" type="textarea" :rows="10"
            placeholder='{"query":{"bool":{"must":[{"term":{"status":"PAID"}}],"filter":[{"range":{"amount":{"gte":50}}}]},"sort":[{"amount":"desc"}],"from":0,"size":10}' />
          <el-input v-if="dslResult" v-model="dslResult" type="textarea" :rows="18"
            readonly class="dsl-result-input" placeholder="" />
        </el-tab-pane>

        <!-- ================= 同步 ================= -->
        <el-tab-pane label="同步" name="sync">
          <h4 class="section-title">数据源（OceanBase / MySQL）</h4>
          <div class="toolbar">
            <span class="hint">密码仅保存在本机 {data-dir}/es/sync/config.json，控制台不回显</span>
            <el-button type="primary" @click="openDatasource(null)">新增数据源</el-button>
          </div>
          <el-table :data="datasources" size="small" border>
            <el-table-column prop="name" label="名称" width="160" />
            <el-table-column label="类型" width="110">
              <template #default="{ row }">
                <el-tag :type="dsTypeTag(row.type)" size="small">{{ dsTypeLabel(row.type) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="jdbcUrl" label="JDBC URL" min-width="320" />
            <el-table-column prop="username" label="用户" width="120" />
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button size="small" :loading="testingId === row.id" @click="testDs(row)">测试</el-button>
                <el-button size="small" @click="openDatasource(row)">编辑</el-button>
                <el-popconfirm title="确认删除该数据源？" @confirm="removeDs(row.id)">
                  <template #reference>
                    <el-button size="small" type="danger">删除</el-button>
                  </template>
                </el-popconfirm>
              </template>
            </el-table-column>
          </el-table>

          <h4 class="section-title">同步任务（手动全量，SELECT → 本地索引）</h4>
          <div class="toolbar">
            <span class="hint">任务 = 数据源 + SELECT 语句 + 目标索引；主键列作 _id，可配字段重命名</span>
            <el-button type="primary" @click="openTask(null)">新增任务</el-button>
          </div>
          <el-table :data="tasks" size="small" border>
            <el-table-column prop="name" label="名称" width="140" />
            <el-table-column label="类型" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="row.taskType === 'table' ? 'primary' : 'info'">
                  {{ row.taskType === 'table' ? '表同步' : '自定义SQL' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="datasourceName" label="数据源" width="140" />
            <el-table-column label="来源" min-width="260" show-overflow-tooltip>
              <template #default="{ row }">
                {{ row.taskType === 'table' ? row.tableName + (row.whereClause ? ' WHERE ' + row.whereClause : '') : row.sql }}
              </template>
            </el-table-column>
            <el-table-column label="目标" width="180">
              <template #default="{ row }">{{ row.targetIndex }} / {{ row.targetType }}</template>
            </el-table-column>
            <el-table-column label="选项" width="120">
              <template #default="{ row }">
                <el-tag v-if="row.clearBeforeRun" type="warning" size="small">先清空</el-tag>
                <el-tag v-else type="info" size="small" effect="plain">追加</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button size="small" type="success" :loading="runningTaskId === row.id"
                  :disabled="status.syncRunning" @click="runTask(row)">
                  运行
                </el-button>
                <el-button size="small" @click="openTask(row)">编辑</el-button>
                <el-popconfirm title="确认删除该任务？" @confirm="removeTask(row.id)">
                  <template #reference>
                    <el-button size="small" type="danger">删除</el-button>
                  </template>
                </el-popconfirm>
              </template>
            </el-table-column>
          </el-table>

          <h4 class="section-title">最近执行</h4>
          <el-table :data="runs" size="small" border>
            <el-table-column prop="taskName" label="任务" width="160" />
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag :type="row.status === 'success' ? 'success' : row.status === 'failed' ? 'danger' : 'warning'"
                  size="small">{{ row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="synced" label="同步行数" width="100" />
            <el-table-column label="耗时" width="100">
              <template #default="{ row }">{{ row.endTime - row.startTime }}ms</template>
            </el-table-column>
            <el-table-column label="结束时间" width="170">
              <template #default="{ row }">{{ row.endTime ? fmtTime(row.endTime) : '-' }}</template>
            </el-table-column>
            <el-table-column prop="error" label="错误" min-width="240" show-overflow-tooltip />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-main>

    <!-- 新建索引 -->
    <el-dialog v-model="createVisible" title="新建索引" width="560">
      <el-form label-width="90px">
        <el-form-item label="索引名"><el-input v-model="createForm.name" placeholder="小写字母/数字/._-，例如 order_v1" /></el-form-item>
        <el-form-item label="settings"><el-input v-model="createForm.settings" type="textarea" :rows="4" placeholder='{"number_of_shards":1}' /></el-form-item>
        <el-form-item label="mappings"><el-input v-model="createForm.mappings" type="textarea" :rows="4" placeholder='{"order":{"properties":{"status":{"type":"keyword"}}}}' /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 新增/编辑文档 -->
    <el-dialog v-model="docVisible" :title="docForm.isEdit ? '编辑文档' : '新增文档'" width="560">
      <el-form label-width="90px">
        <el-form-item label="_id">
          <el-input v-model="docForm.id" :disabled="docForm.isEdit" placeholder="留空则自动生成" />
        </el-form-item>
        <el-form-item label="source">
          <el-input v-model="docForm.source" type="textarea" :rows="10" placeholder='{"orderNo":"SO-1","amount":100}' />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="docVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitDoc">保存</el-button>
      </template>
    </el-dialog>

    <!-- 文档详情 -->
    <el-dialog v-model="docDetailVisible" :title="'文档详情 · ' + docDetail.id" width="680">
      <el-input v-model="docDetail.json" type="textarea" :rows="16"
        readonly class="dsl-result-input" placeholder="" />
      <template #footer>
        <el-button @click="docDetailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 数据源 -->
    <el-dialog v-model="dsVisible" :title="dsForm.id ? '编辑数据源' : '新增数据源'" width="600">
      <el-form label-width="90px">
        <el-form-item label="类型">
          <el-radio-group v-model="dsForm.type" @change="applyDsTemplate">
            <el-radio-button value="oceanbase">OceanBase</el-radio-button>
            <el-radio-button value="mysql">MySQL</el-radio-button>
            <el-radio-button value="oracle">Oracle</el-radio-button>
            <el-radio-button value="custom">其他</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="dsForm.name" /></el-form-item>
        <el-form-item label="JDBC URL">
          <el-input v-model="dsForm.jdbcUrl" :placeholder="dsUrlPlaceholder(dsForm.type)" />
          <span class="hint">{{ dsUrlHint(dsForm.type) }}</span>
        </el-form-item>
        <el-form-item label="用户名"><el-input v-model="dsForm.username" /></el-form-item>
        <el-form-item label="密码">
          <el-input v-model="dsForm.password" type="password" show-password
            :placeholder="dsForm.id ? '留空保持原密码' : ''" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dsVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitDs">保存</el-button>
      </template>
    </el-dialog>

    <!-- 任务 -->
    <el-dialog v-model="taskVisible" :title="taskForm.id ? '编辑任务' : '新增任务'" width="680">
      <el-form label-width="100px">
        <el-form-item label="任务类型">
          <el-radio-group v-model="taskForm.taskType">
            <el-radio-button value="table">表同步</el-radio-button>
            <el-radio-button value="sql">自定义 SQL</el-radio-button>
          </el-radio-group>
          <span class="hint">更多类型规划中；自定义 SQL 兼容存量任务</span>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="taskForm.name" /></el-form-item>
        <el-form-item label="数据源">
          <el-select v-model="taskForm.datasourceId" placeholder="选择数据源">
            <el-option v-for="d in datasources" :key="d.id" :label="d.name" :value="d.id" />
          </el-select>
        </el-form-item>

        <template v-if="taskForm.taskType === 'table'">
          <el-form-item label="表名">
            <div class="inline-row">
              <el-input v-model="taskForm.tableName" placeholder="表名，可带 schema 前缀：uat_account.T_ORDER" />
              <el-button :disabled="!taskForm.datasourceId || !taskForm.tableName.trim()"
                :loading="columnsLoading" @click="loadTableColumns">取表结构</el-button>
            </div>
          </el-form-item>
          <el-form-item label="WHERE 条件">
            <el-input v-model="taskForm.whereClause" type="textarea" :rows="2"
              placeholder="WHERE 之后的内容（可含 ORDER BY）：status = 1 AND create_time > '2026-01-01'" />
            <span class="hint">留空同步全表；禁止分号与注释</span>
          </el-form-item>
          <el-form-item label="SQL 预览">
            <code class="sql-preview">{{ tableSqlPreview }}</code>
          </el-form-item>
        </template>
        <el-form-item v-else label="SQL">
          <el-input v-model="taskForm.sql" type="textarea" :rows="4" placeholder="SELECT id, order_no, amount FROM t_order WHERE status = 1" />
        </el-form-item>

        <el-form-item label="目标索引">
          <el-input v-model="taskForm.targetIndex" placeholder="order_v1" />
        </el-form-item>
        <el-form-item label="_id 列">
          <el-input v-model="taskForm.idColumn" placeholder="默认自动取 id/ID 列；都没有则生成 row-N" />
        </el-form-item>
        <el-form-item label="字段映射">
          <div class="mapping-block">
            <el-input v-model="taskForm.fieldMapping" type="textarea" :rows="4"
              placeholder='源列名: 目标字段名，每行一个；点"取表结构"自动生成，可再修改' />
            <span class="hint">每行 `源列名: 目标字段名`；未列出的列按下方开关处理</span>
          </div>
        </el-form-item>
        <el-form-item label="列转小写">
          <el-switch v-model="taskForm.lowercaseFields" />
          <span class="hint">默认关闭：字段按原列名存储（Oracle 列即大写）；开启后未显式映射的列自动转小写</span>
        </el-form-item>
        <el-form-item label="先清空">
          <el-switch v-model="taskForm.clearBeforeRun" />
          <span class="hint">运行前清空目标索引文档（保留 mappings）</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="taskVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitTask">保存</el-button>
      </template>
    </el-dialog>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { Back, Refresh } from '@element-plus/icons-vue'
import { api } from './types'
import type {
  EsDocsPageJson,
  EsDatasourceJson,
  EsIndexJson,
  EsRunJson,
  EsStatusJson,
  EsTaskJson,
} from './types'

const tab = ref('indices')
const autoRefresh = ref(true)
const status = ref<EsStatusJson>({ enabled: true, started: false, httpPort: 9200, clusterName: '', indexCount: 0, docCount: 0, syncRunning: false })
const indices = ref<EsIndexJson[]>([])
const indexFilter = ref('')
const saving = ref(false)

// docs tab
const docIndex = ref('')
const docsPage = ref<EsDocsPageJson>({ total: 0, from: 0, docs: [] })
const pageSize = 20
const docFrom = ref(0)

/** 摘要列：取第一条文档 _source 的前 4 个字段（同批数据结构一致）。 */
const docColumns = computed(() => {
  const first = docsPage.value.docs[0]?._source
  return first ? Object.keys(first).slice(0, 4) : []
})

function cellPreview(v: unknown): string {
  if (v === null || v === undefined) return ''
  const s = typeof v === 'object' ? JSON.stringify(v) : String(v)
  return s.length > 50 ? s.slice(0, 50) + '…' : s
}

const docDetailVisible = ref(false)
const docDetail = ref({ id: '', json: '' })

function openDocDetail(row: { _id: string; _source?: Record<string, unknown> }) {
  docDetail.value = { id: row._id, json: JSON.stringify(row._source ?? {}, null, 2) }
  docDetailVisible.value = true
}

// dsl tab
const dslIndex = ref('')
const dslBody = ref('{\n  "query": { "match_all": {} },\n  "size": 10\n}')
const dslResult = ref('')
const dslLoading = ref(false)

// sync tab
const datasources = ref<EsDatasourceJson[]>([])
const tasks = ref<EsTaskJson[]>([])
const runs = ref<EsRunJson[]>([])
const testingId = ref('')
const runningTaskId = ref('')

// dialogs
const createVisible = ref(false)
const createForm = ref({ name: '', settings: '', mappings: '' })
const docVisible = ref(false)
const docForm = ref({ isEdit: false, id: '', source: '' })
const dsVisible = ref(false)
const dsForm = ref({ id: '', type: 'oceanbase', name: '', jdbcUrl: '', username: '', password: '' })

const DS_TEMPLATES: Record<string, string> = {
  oceanbase: 'jdbc:oceanbase://127.0.0.1:2883/db_name?useSSL=false&useCompatibleMetadata=true&characterEncoding=utf-8',
  mysql: 'jdbc:mysql://127.0.0.1:3306/db_name?useSSL=false&characterEncoding=utf-8',
  oracle: 'jdbc:oracle:thin:@//127.0.0.1:1521/service_name',
  custom: '',
}

function dsTypeLabel(t: string): string {
  if (t === 'oceanbase') return 'OceanBase'
  if (t === 'mysql') return 'MySQL'
  if (t === 'oracle') return 'Oracle'
  return '其他'
}

function dsTypeTag(t: string): 'warning' | 'success' | 'danger' | 'info' {
  if (t === 'oceanbase') return 'warning'
  if (t === 'mysql') return 'success'
  if (t === 'oracle') return 'danger'
  return 'info'
}

function dsUrlPlaceholder(t: string): string {
  if (t === 'custom') return '任意 JDBC URL（需对应驱动在 server classpath）'
  return DS_TEMPLATES[t] || ''
}

function dsUrlHint(t: string): string {
  if (t === 'oceanbase') return 'Oracle 模式租户任务 SQL 用 Oracle 语法（ROWNUM 分页、FROM DUAL）'
  if (t === 'mysql') return 'MySQL 及 OceanBase MySQL 租户'
  if (t === 'oracle') return 'server 已内置 ojdbc8 驱动；列名默认大写，可配字段映射转小写'
  return '自定义任意 JDBC URL，能否连接取决于 server 是否带了对应驱动'
}

/** 切换类型时若 URL 为空或还是另一类型的模板，则替换为新模板，方便直接改 host/db。 */
function applyDsTemplate() {
  const tpl = DS_TEMPLATES[dsForm.value.type]
  if (!tpl) return
  const cur = dsForm.value.jdbcUrl
  if (!cur || Object.values(DS_TEMPLATES).includes(cur)) {
    dsForm.value.jdbcUrl = tpl
  }
}
const taskVisible = ref(false)
const taskForm = ref({ id: '', taskType: 'table', name: '', datasourceId: '', tableName: '', whereClause: '', sql: '', targetIndex: '', idColumn: '', fieldMapping: '', lowercaseFields: false, clearBeforeRun: false })
const columnsLoading = ref(false)

const tableSqlPreview = computed(() => {
  const f = taskForm.value
  const t = f.tableName.trim() || '<表名>'
  return `SELECT * FROM ${t}` + (f.whereClause.trim() ? ` WHERE ${f.whereClause.trim()}` : '')
})

const filteredIndices = computed(() =>
  indices.value.filter((i) => !indexFilter.value || i.name.includes(indexFilter.value)),
)

function goHome() {
  location.hash = '#/'
}

function json(v: unknown): string {
  return JSON.stringify(v)
}

function fmtTime(t: number): string {
  if (!t) return '-'
  const d = new Date(t)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

async function refreshAll() {
  try {
    status.value = await api.esStatus()
    indices.value = await api.esIndices()
    if (!docIndex.value && indices.value.length) docIndex.value = indices.value[0].name
    if (!dslIndex.value && indices.value.length) dslIndex.value = indices.value[0].name
    if (docIndex.value) await loadDocs()
    if (tab.value === 'sync') {
      datasources.value = await api.esDatasources()
      tasks.value = await api.esTasks()
      runs.value = await api.esRuns()
    }
  } catch (e) {
    // keep last known state; header alert already communicates "not started"
    console.warn('refresh failed', e)
  }
}

async function loadDocs() {
  if (!docIndex.value) return
  docsPage.value = await api.esDocs(docIndex.value, docFrom.value, pageSize)
}

// ---------------- indices

function openCreateIndex() {
  createForm.value = { name: '', settings: '', mappings: '' }
  createVisible.value = true
}

async function submitCreate() {
  const name = createForm.value.name.trim()
  if (!name) {
    ElMessage.warning('索引名必填')
    return
  }
  let settings = {}
  let mappings = {}
  try {
    if (createForm.value.settings.trim()) settings = JSON.parse(createForm.value.settings)
    if (createForm.value.mappings.trim()) mappings = JSON.parse(createForm.value.mappings)
  } catch (e) {
    ElMessage.error('settings/mappings 不是合法 JSON: ' + (e as Error).message)
    return
  }
  saving.value = true
  try {
    await api.esCreateIndex(name, settings, mappings)
    ElMessage.success('索引已创建')
    createVisible.value = false
    await refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    saving.value = false
  }
}

async function removeIndex(name: string) {
  try {
    await api.esDeleteIndex(name)
    ElMessage.success('已删除 ' + name)
    await refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function browse(name: string) {
  docIndex.value = name
  docFrom.value = 0
  tab.value = 'docs'
  loadDocs()
}

function debug(name: string) {
  dslIndex.value = name
  tab.value = 'dsl'
}

// ---------------- docs

function openEditDoc(row: { _id: string; _source: Record<string, unknown> } | null) {
  docForm.value = row
    ? { isEdit: true, id: row._id, source: JSON.stringify(row._source, null, 2) }
    : { isEdit: false, id: '', source: '' }
  docVisible.value = true
}

async function submitDoc() {
  let source: Record<string, unknown>
  try {
    source = JSON.parse(docForm.value.source || '{}')
  } catch (e) {
    ElMessage.error('source 不是合法 JSON: ' + (e as Error).message)
    return
  }
  const id = docForm.value.id.trim() || 'auto-' + Date.now()
  saving.value = true
  try {
    await api.esPutDoc(docIndex.value, id, source)
    ElMessage.success('文档已保存')
    docVisible.value = false
    await loadDocs()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    saving.value = false
  }
}

async function removeDoc(id: string) {
  try {
    await api.esDeleteDoc(docIndex.value, id)
    ElMessage.success('已删除 ' + id)
    await loadDocs()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

// ---------------- dsl

async function runDsl() {
  if (!dslIndex.value) return
  let body: Record<string, unknown>
  try {
    body = dslBody.value.trim() ? JSON.parse(dslBody.value) : { query: { match_all: {} } }
  } catch (e) {
    ElMessage.error('DSL 不是合法 JSON: ' + (e as Error).message)
    return
  }
  dslLoading.value = true
  try {
    const result = await api.esSearch(dslIndex.value, body)
    dslResult.value = JSON.stringify(result, null, 2)
  } catch (e) {
    dslResult.value = '查询失败: ' + (e as Error).message
  } finally {
    dslLoading.value = false
  }
}

// ---------------- sync

function openDatasource(row: EsDatasourceJson | null) {
  dsForm.value = row
    ? { id: row.id, type: row.type || 'custom', name: row.name, jdbcUrl: row.jdbcUrl, username: row.username, password: '' }
    : { id: '', type: 'oceanbase', name: '', jdbcUrl: '', username: '', password: '' }
  if (!row) applyDsTemplate()
  dsVisible.value = true
}

async function submitDs() {
  const form = dsForm.value
  if (!form.name.trim() || !form.jdbcUrl.trim()) {
    ElMessage.warning('名称与 JDBC URL 必填')
    return
  }
  saving.value = true
  try {
    if (form.id) {
      await api.esUpdateDatasource(form.id, {
        type: form.type, name: form.name, jdbcUrl: form.jdbcUrl,
        username: form.username, password: form.password,
      })
    } else {
      await api.esSaveDatasource({
        type: form.type, name: form.name, jdbcUrl: form.jdbcUrl,
        username: form.username, password: form.password,
      })
    }
    ElMessage.success('数据源已保存')
    dsVisible.value = false
    datasources.value = await api.esDatasources()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    saving.value = false
  }
}

async function testDs(row: EsDatasourceJson) {
  testingId.value = row.id
  try {
    const r = await api.esTestDatasource(row.id)
    if (r.ok) {
      ElNotification.success({ title: '连接成功', message: row.name })
    } else {
      ElNotification.error({ title: '连接失败', message: r.message, duration: 8000 })
    }
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    testingId.value = ''
  }
}

async function removeDs(id: string) {
  try {
    await api.esDeleteDatasource(id)
    datasources.value = await api.esDatasources()
    ElMessage.success('已删除')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function openTask(row: EsTaskJson | null) {
  if (row) {
    taskForm.value = {
      id: row.id, taskType: row.taskType || 'sql', name: row.name,
      datasourceId: row.datasourceId, tableName: row.tableName || '', whereClause: row.whereClause || '',
      sql: row.sql,
      targetIndex: row.targetIndex, idColumn: row.idColumn,
      fieldMapping: Object.entries(row.fieldMapping || {})
        .map(([k, v]) => `${k}: ${v}`).join('\n'),
      lowercaseFields: row.lowercaseFields !== false,
      clearBeforeRun: row.clearBeforeRun,
    }
  } else {
    taskForm.value = { id: '', taskType: 'table', name: '', datasourceId: '', tableName: '', whereClause: '', sql: '', targetIndex: '', idColumn: '', fieldMapping: '', lowercaseFields: true, clearBeforeRun: false }
  }
  taskVisible.value = true
}

/** 读取表结构并自动生成全字段映射，目标默认与列名一致（保持大写），可改成别的字段名。 */
async function loadTableColumns() {
  const f = taskForm.value
  const table = f.tableName.trim()
  if (!f.datasourceId || !table) return
  columnsLoading.value = true
  try {
    const columns = await api.esTableColumns(f.datasourceId, table)
    if (!columns.length) {
      ElMessage.warning('该表没有返回任何列，请检查表名')
      return
    }
    // 保留用户已显式写过的映射行，只补缺失的列（目标默认原列名）
    const existing = parseFieldMapping(f.fieldMapping)
    const lines: string[] = []
    for (const col of columns) {
      const target = existing[col.name] ?? col.name
      lines.push(`${col.name}: ${target}`)
    }
    f.fieldMapping = lines.join('\n')
    ElMessage.success(`已按表结构生成 ${columns.length} 个字段映射（目标默认与列名一致，可修改）`)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    columnsLoading.value = false
  }
}

function parseFieldMapping(text: string): Record<string, string> {
  const out: Record<string, string> = {}
  for (const line of text.split('\n')) {
    const t = line.trim()
    if (!t || !t.includes(':')) continue
    const idx = t.indexOf(':')
    out[t.slice(0, idx).trim()] = t.slice(idx + 1).trim()
  }
  return out
}

async function submitTask() {
  const form = taskForm.value
  if (!form.name.trim() || !form.datasourceId || !form.targetIndex.trim()) {
    ElMessage.warning('名称、数据源、目标索引必填')
    return
  }
  if (form.taskType === 'table' && !form.tableName.trim()) {
    ElMessage.warning('表同步任务必须填写表名')
    return
  }
  if (form.taskType !== 'table' && !form.sql.trim().toUpperCase().startsWith('SELECT')) {
    ElMessage.warning('SQL 必须以 SELECT 开头')
    return
  }
  const def = {
    taskType: form.taskType, tableName: form.tableName, whereClause: form.whereClause,
    name: form.name, datasourceId: form.datasourceId, sql: form.sql,
    targetIndex: form.targetIndex, idColumn: form.idColumn,
    fieldMapping: parseFieldMapping(form.fieldMapping),
    lowercaseFields: form.lowercaseFields, clearBeforeRun: form.clearBeforeRun,
  }
  saving.value = true
  try {
    if (form.id) {
      await api.esUpdateTask(form.id, def)
    } else {
      await api.esSaveTask(def)
    }
    ElMessage.success('任务已保存')
    taskVisible.value = false
    tasks.value = await api.esTasks()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    saving.value = false
  }
}

async function runTask(row: EsTaskJson) {
  runningTaskId.value = row.id
  try {
    await api.esRunTask(row.id)
    ElMessage.success('同步已开始（单线程排队执行）')
    tab.value = 'sync'
    // poll a few times until finished
    const timer = setInterval(async () => {
      runs.value = await api.esRuns()
      status.value = await api.esStatus()
      tasks.value = await api.esTasks()
      if (!status.value.syncRunning) {
        clearInterval(timer)
        runningTaskId.value = ''
        const last = runs.value[0]
        if (last) {
          if (last.status === 'success') {
            ElNotification.success({ title: '同步完成', message: `${last.taskName}: ${last.synced} 行` })
          } else if (last.status === 'failed') {
            ElNotification.error({ title: '同步失败', message: last.error || '', duration: 10000 })
          }
        }
        await refreshAll()
      }
    }, 1000)
  } catch (e) {
    runningTaskId.value = ''
    ElMessage.error((e as Error).message)
    return
  }
}

async function removeTask(id: string) {
  try {
    await api.esDeleteTask(id)
    tasks.value = await api.esTasks()
    ElMessage.success('已删除')
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

let timer: ReturnType<typeof setInterval> | undefined

onMounted(() => {
  refreshAll()
  timer = setInterval(() => {
    if (autoRefresh.value) refreshAll()
  }, 10000)
})
onBeforeUnmount(() => clearInterval(timer))
</script>

<style scoped>
.es-layout {
  min-height: 100vh;
  background: #f5f7fa;
}
.es-header {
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
.down-alert {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}
.filter-input {
  width: 260px;
}
.src {
  font-size: 12px;
  color: #606266;
  word-break: break-all;
}
.pager {
  margin-top: 12px;
}
.section-title {
  margin: 18px 0 10px;
  color: #303133;
}
.dsl-result-input :deep(textarea) {
  background: #1f2d3d;
  color: #d7e3f4;
  border: none;
  border-radius: 4px;
  font-size: 12px;
  font-family: Consolas, Menlo, monospace;
  resize: vertical;
}
.inline-row {
  display: flex;
  gap: 8px;
  width: 100%;
}
.mapping-block {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.sql-preview {
  display: block;
  background: #f4f6f8;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
  padding: 8px 10px;
  font-size: 12px;
  color: #476582;
  word-break: break-all;
}
</style>

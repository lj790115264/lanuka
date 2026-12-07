<template>
  <el-container class="layout">
    <el-header class="header">
      <div class="brand">
        <el-button :icon="Back" circle plain size="small" title="返回模块首页" @click="goHome" />
        <span class="logo">DevHelper · 注册中心</span>
        <span class="sub">协议兼容 Spring Cloud Eureka</span>
      </div>
      <div class="tools">
        <el-switch v-model="autoRefresh" active-text="自动刷新(5s)" />
        <el-button :icon="Refresh" circle title="立即刷新" @click="load()" />
      </div>
    </el-header>

    <el-main>
      <!-- server status -->
      <el-row :gutter="12" class="stat-row">
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">运行时长</div>
            <div class="stat-value">{{ uptimeText }}</div>
          </el-card>
        </el-col>
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">实例总数</div>
            <div class="stat-value">
              {{ data?.totalInstances ?? '-' }}
              <span class="stat-attr">{{ data?.apps.length ?? '-' }} 个应用</span>
            </div>
          </el-card>
        </el-col>
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">每分钟续约 / 阈值</div>
            <div class="stat-value">
              {{ data?.server.renewsLastMin ?? '-' }}
              <span class="stat-attr">/ {{ data?.server.renewalThreshold ?? '-' }}</span>
            </div>
          </el-card>
        </el-col>
        <el-col :span="6">
          <el-card shadow="never" class="stat">
            <div class="stat-label">自我保护</div>
            <div class="stat-value">
              <el-tag v-if="data?.server.belowRenewThreshold" type="warning">低于阈值（已开启）</el-tag>
              <el-tag v-else type="success">正常</el-tag>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <el-alert
        v-if="data?.server.belowRenewThreshold"
        type="warning"
        :closable="false"
        class="warn"
        title="续约低于阈值：服务器处于自我保护模式，真实客户端下线后不会被自动剔除（手动添加的实例永不剔除，不受影响）。这是手动实例不发心跳的预期行为；如需自动剔除死掉的客户端，配置 eureka.server.enable-self-preservation: false"
      />

      <!-- toolbar -->
      <div class="toolbar">
        <el-input
          v-model="filter"
          placeholder="按服务名 / 实例 ID / IP 过滤"
          clearable
          style="width: 320px"
          :prefix-icon="Search"
        />
        <el-button type="primary" :icon="Plus" @click="dialog?.open()">新增手动服务</el-button>
        <span class="legend">
          <el-tag size="small" color="#e8f4ff">手动录入</el-tag>
          <el-tag size="small" type="info">客户端注册</el-tag>
        </span>
      </div>

      <!-- instance table -->
      <el-table :data="rows" v-loading="loading" row-key="key" size="default" stripe>
        <el-table-column label="应用" width="200">
          <template #default="{ row }">
            <b>{{ row.appName }}</b>
          </template>
        </el-table-column>
        <el-table-column prop="instanceId" label="实例 ID" min-width="230" show-overflow-tooltip />
        <el-table-column label="地址" width="150">
          <template #default="{ row }">{{ row.ipAddr }}:{{ row.port }}</template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" size="small">{{ row.status }}</el-tag>
            <el-tag
              v-if="row.overriddenStatus !== 'UNKNOWN'"
              :type="statusTag(row.overriddenStatus)"
              size="small"
              effect="plain"
              class="ml4"
            >
              覆盖: {{ row.overriddenStatus }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.manual" size="small" color="#e8f4ff">手动录入</el-tag>
            <el-tag v-else size="small" type="info">客户端</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最后心跳" width="120">
          <template #default="{ row }">{{ agoText(row.lastRenewal) }}</template>
        </el-table-column>
        <el-table-column label="元数据" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ metadataText(row.metadata) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-dropdown trigger="click" @command="(c: string) => onStatusCommand(row, c)">
              <el-button size="small">
                状态
                <el-icon class="el-icon--right"><arrow-down /></el-icon>
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item
                    v-for="s in statuses"
                    :key="s"
                    :command="s"
                    :disabled="row.status === s"
                  >
                    置为 {{ s }}
                  </el-dropdown-item>
                  <el-dropdown-item
                    v-if="row.overriddenStatus !== 'UNKNOWN'"
                    divided
                    command="__restore"
                  >
                    恢复（删除覆盖）
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <el-button
              v-if="row.manual"
              size="small"
              type="primary"
              plain
              class="ml4"
              @click="editRow(row)"
            >
              编辑
            </el-button>
            <el-popconfirm
              v-if="row.manual"
              title="确认删除该手动服务？"
              confirm-button-text="删除"
              cancel-button-text="取消"
              @confirm="removeRow(row)"
            >
              <template #reference>
                <el-button size="small" type="danger" plain class="ml4">删除</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </el-main>

    <ManualServiceDialog ref="dialog" @saved="load()" />
  </el-container>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { ArrowDown, Back, Plus, Refresh, Search } from '@element-plus/icons-vue'
import { api, type InstanceJson, type ManualDefinition, type OverviewJson } from './types'
import ManualServiceDialog from './ManualServiceDialog.vue'

const statuses = ['UP', 'DOWN', 'STARTING', 'OUT_OF_SERVICE', 'UNKNOWN']

interface Row {
  key: string
  appName: string
  instanceId: string
  ipAddr: string
  port: number
  status: string
  overriddenStatus: string
  manual: boolean
  metadata: Record<string, string>
  lastRenewal: number
  def?: ManualDefinition
}

const data = ref<OverviewJson | null>(null)
const loading = ref(false)
const autoRefresh = ref(true)
const filter = ref('')
const dialog = ref<InstanceType<typeof ManualServiceDialog>>()
let timer: ReturnType<typeof setInterval> | undefined

async function load() {
  loading.value = true
  try {
    data.value = await api.overview()
  } catch (e) {
    ElNotification.error({ title: '加载失败', message: (e as Error).message })
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  load()
  timer = setInterval(() => {
    if (autoRefresh.value) load()
  }, 5000)
})
onBeforeUnmount(() => clearInterval(timer))

function goHome() {
  location.hash = '#/'
}

const rows = computed<Row[]>(() => {
  const out: Row[] = []
  for (const app of data.value?.apps ?? []) {
    for (const inst of app.instances) {
      const f = filter.value.trim().toLowerCase()
      if (
        f &&
        !`${app.name} ${inst.instanceId} ${inst.ipAddr}`.toLowerCase().includes(f)
      ) {
        continue
      }
      out.push({
        key: `${app.name}/${inst.instanceId}`,
        appName: app.name,
        instanceId: inst.instanceId,
        ipAddr: inst.ipAddr,
        port: inst.port,
        status: inst.status,
        overriddenStatus: inst.overriddenStatus,
        manual: inst.manual,
        metadata: inst.metadata ?? {},
        lastRenewal: inst.leaseInfo?.lastRenewalTimestamp ?? 0,
        def: inst.manual ? toDef(app.name, inst) : undefined,
      })
    }
  }
  return out
})

function toDef(appName: string, inst: InstanceJson): ManualDefinition {
  return {
    appName,
    instanceId: inst.instanceId,
    hostName: inst.hostName,
    ipAddr: inst.ipAddr,
    port: inst.port,
    vipAddress: inst.vipAddress,
    status: inst.status,
    metadata: inst.metadata ?? {},
  }
}

const uptimeText = computed(() => fmtDuration(data.value?.server.uptimeMs ?? 0))

function fmtDuration(ms: number): string {
  if (!ms) return '-'
  const s = Math.floor(ms / 1000)
  const d = Math.floor(s / 86400)
  const h = Math.floor((s % 86400) / 3600)
  const m = Math.floor((s % 3600) / 60)
  if (d > 0) return `${d}天 ${h}时 ${m}分`
  if (h > 0) return `${h}时 ${m}分`
  return `${m}分 ${s % 60}秒`
}

function agoText(ts: number): string {
  if (!ts) return '-'
  const diff = Math.max(0, Date.now() - ts)
  if (diff < 5000) return '刚刚'
  if (diff < 3600000) return `${Math.floor(diff / 1000)} 秒前`
  return `${Math.floor(diff / 60000)} 分钟前`
}

function statusTag(status: string): 'success' | 'danger' | 'warning' | 'info' {
  switch (status) {
    case 'UP':
      return 'success'
    case 'DOWN':
      return 'danger'
    case 'STARTING':
      return 'warning'
    default:
      return 'info'
  }
}

function metadataText(meta: Record<string, string>): string {
  const entries = Object.entries(meta ?? {})
  if (!entries.length) return '-'
  return entries.map(([k, v]) => `${k}=${v}`).join(', ')
}

async function onStatusCommand(row: Row, command: string) {
  try {
    if (command === '__restore') {
      await api.clearStatusOverride(row.appName, row.instanceId, 'UP')
      ElMessage.success('已删除状态覆盖')
    } else if (row.manual) {
      await fetch(
        `/admin/api/manual/${encodeURIComponent(row.appName)}/${encodeURIComponent(row.instanceId)}/status?value=${command}`,
        { method: 'PUT' },
      ).then(async (r) => {
        if (!r.ok) throw new Error(`HTTP ${r.status}`)
      })
      ElMessage.success(`已置为 ${command}`)
    } else {
      await api.setStatus(row.appName, row.instanceId, command)
      ElMessage.success(`已置为 ${command}`)
    }
    load()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function editRow(row: Row) {
  dialog.value?.open(row.def)
}

async function removeRow(row: Row) {
  try {
    await api.deleteManual(row.appName, row.instanceId)
    ElMessage.success('已删除')
    load()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}
</script>

<style>
body {
  margin: 0;
  background: #f5f7fa;
  font-family: 'Segoe UI', 'PingFang SC', 'Microsoft YaHei', sans-serif;
}
.layout {
  min-height: 100vh;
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
  align-items: baseline;
  gap: 12px;
}
.logo {
  font-size: 20px;
  font-weight: 700;
  letter-spacing: 0.5px;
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
.stat .stat-label {
  font-size: 12px;
  color: #909399;
}
.stat .stat-value {
  font-size: 22px;
  font-weight: 600;
  margin-top: 4px;
}
.stat-attr {
  font-size: 12px;
  color: #909399;
  font-weight: 400;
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
.legend {
  margin-left: auto;
  display: flex;
  gap: 8px;
}
.ml4 {
  margin-left: 4px;
}
</style>

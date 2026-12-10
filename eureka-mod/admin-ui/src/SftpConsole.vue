<template>
  <el-container class="sftp-layout">
    <el-header class="sftp-header">
      <div class="header-left">
        <el-button text class="back-btn" @click="goHome">
          <el-icon><Back /></el-icon> 模块首页
        </el-button>
        <span class="logo">SFTP 服务端</span>
        <span class="sub">FileZilla / scp / 代码 JSch 直连本机 · 密码或公钥认证</span>
      </div>
      <div class="header-right">
        <span class="hint">自动刷新(5s)</span>
        <el-switch v-model="autoRefresh" />
        <el-button :icon="Refresh" circle @click="refreshAll" />
      </div>
    </el-header>

    <el-main>
      <el-alert v-if="status.enabled === false" type="error" :closable="false" class="down-alert"
        title="SFTP 模块未启用（devhelper.sftp.enabled=false）" />
      <el-alert v-else-if="status.started === false" type="error" :closable="false" class="down-alert"
        :title="`SFTP 服务端未运行${status.error ? '：' + status.error : ''}（文件浏览仍可用）`" />

      <el-tabs v-model="tab">
        <!-- ================= 文件浏览（SFTP 根目录） ================= -->
        <el-tab-pane label="文件浏览" name="files">
          <div class="toolbar">
            <el-button :disabled="!canGoUp" @click="goFileUp">上级</el-button>
            <el-button @click="loadFiles">刷新</el-button>
            <div class="breadcrumb">
              <span class="crumb" :class="{ current: pathSegments.length === 0 }" @click="goFilePath(0)">/</span>
              <template v-for="(seg, i) in pathSegments" :key="i">
                <span class="sep">/</span>
                <span class="crumb" :class="{ current: i === pathSegments.length - 1 }" @click="goFilePath(i + 1)">{{ seg }}</span>
              </template>
            </div>
            <span class="hint">双击目录进入；客户端上传的文件在这里直接查看/下载/清理</span>
          </div>
          <el-table :data="fileEntries" size="small" border empty-text="目录为空">
            <el-table-column label="名称" min-width="280">
              <template #default="{ row }">
                <span class="entry-name" :class="{ dir: row.dir }" @dblclick="openFileEntry(row)">
                  <el-icon v-if="row.dir"><FolderOpened /></el-icon>
                  <el-icon v-else><Document /></el-icon>
                  {{ row.name }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="大小" width="110">
              <template #default="{ row }">{{ row.dir ? '-' : fmtSize(row.size) }}</template>
            </el-table-column>
            <el-table-column label="修改时间" width="170">
              <template #default="{ row }">{{ fmtTime(row.mtime) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="160" fixed="right">
              <template #default="{ row }">
                <el-button v-if="!row.dir" size="small" type="success" :loading="downloading === row.name"
                  @click="downloadFile(row)">下载</el-button>
                <el-popconfirm title="确认删除？目录会递归删除其全部内容" @confirm="removeFile(row)">
                  <template #reference>
                    <el-button size="small" type="danger">删除</el-button>
                  </template>
                </el-popconfirm>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- ================= 服务配置 ================= -->
        <el-tab-pane label="服务配置" name="server">
          <el-card class="info-card" shadow="never">
            <template #header>
              <div class="card-head">
                <span>连接方式</span>
                <el-tag :type="status.started ? 'success' : 'danger'">
                  {{ status.started ? `运行中 · ${status.liveSessions ?? 0} 个会话` : '已停止' }}
                </el-tag>
              </div>
            </template>
            <div class="connect-lines">
              <div class="line">
                <span class="label">SFTP 地址</span>
                <code class="value">sftp://{{ status.username || 'devhelper' }}@{{ host }}:{{ status.port }}</code>
                <el-button size="small" text type="primary" @click="copyAddr">复制</el-button>
              </div>
              <div class="line">
                <span class="label">FileZilla</span>
                <span class="value">主机 {{ host }} · 端口 {{ status.port }} · 协议 SFTP · 用户 {{ status.username || 'devhelper' }} · 密码见配置</span>
              </div>
              <div class="line">
                <span class="label">命令行</span>
                <code class="value">sftp -P {{ status.port }} {{ status.username || 'devhelper' }}@{{ host }}</code>
                <el-button size="small" text type="primary" @click="copyCmd">复制</el-button>
              </div>
              <div class="line">
                <span class="label">根目录</span>
                <span class="value">{{ status.rootDir }}</span>
              </div>
              <div class="line">
                <span class="label">公钥登录</span>
                <span class="value">把客户端公钥（id_*.pub 内容）追加到 {{ status.authorizedKeysPath }}</span>
              </div>
            </div>
          </el-card>

          <div class="toolbar">
            <el-button type="primary" :disabled="status.started" :loading="starting" @click="startServer">启动</el-button>
            <el-button type="warning" plain :disabled="!status.started" :loading="stopping" @click="stopServer">停止</el-button>
            <el-button plain :disabled="!status.started" :loading="restarting" @click="restartServer">重启</el-button>
            <span class="hint">改完配置保存会自动重启监听</span>
          </div>

          <el-card shadow="never">
            <template #header>
              <span>服务配置（持久化在 {data-dir}/sftp/server.json，保存后自动重启）</span>
            </template>
            <el-form label-width="120px" class="config-form">
              <el-form-item label="端口">
                <el-input-number v-model="form.port" :min="1" :max="65535" />
                <span class="hint">默认 2222；客户端连接用的 SSH 端口</span>
              </el-form-item>
              <el-form-item label="用户名">
                <el-input v-model="form.username" class="short-input" />
              </el-form-item>
              <el-form-item label="密码">
                <el-input v-model="form.password" type="password" show-password class="short-input"
                  placeholder="留空表示不修改已存密码" />
                <span class="hint">接口不回显；初始默认 devhelper</span>
              </el-form-item>
              <el-form-item label="根目录">
                <el-input v-model="form.rootDir" class="long-input"
                  :placeholder="`暴露给客户端的本地目录，留空 = ${defaultRoot}`" />
              </el-form-item>
              <el-form-item label="authorized_keys">
                <el-input v-model="form.authorizedKeysPath" class="long-input"
                  :placeholder="`公钥认证文件（OpenSSH 格式），留空 = ${defaultRoot.replace(/root$/, 'authorized_keys')}`" />
              </el-form-item>
              <el-form-item>
                <el-button type="primary" :loading="saving" @click="saveConfig">保存并重启</el-button>
              </el-form-item>
            </el-form>
          </el-card>
        </el-tab-pane>
      </el-tabs>
    </el-main>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { Back, Document, FolderOpened, Refresh } from '@element-plus/icons-vue'
import { api } from './types'
import type { SftpFileJson, SftpStatusJson } from './types'

const tab = ref<'files' | 'server'>('files')
const status = ref<Partial<SftpStatusJson>>({})
const autoRefresh = ref(true)
const host = window.location.hostname || '127.0.0.1'

const form = ref({ port: 2222, username: 'devhelper', password: '', rootDir: '', authorizedKeysPath: '' })
const saving = ref(false)
const starting = ref(false)
const stopping = ref(false)
const restarting = ref(false)

// 文件浏览（SFTP 根目录内容）
const currentPath = ref('')
const fileEntries = ref<SftpFileJson[]>([])
const downloading = ref('')

const defaultRoot = '{data-dir}/sftp/root'

const pathSegments = computed(() => currentPath.value.split('/').filter((s) => s.length > 0))

const canGoUp = computed(() => pathSegments.value.length > 0)

function goHome() {
  location.hash = '#/'
}

function fmtSize(n: number): string {
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  if (n < 1024 * 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB'
  return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB'
}

function fmtTime(t: number): string {
  if (!t) return '-'
  const d = new Date(t)
  const p = (x: number) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

async function refreshAll() {
  try {
    status.value = await api.sftpStatus()
  } catch {
    status.value = { enabled: true, started: false }
  }
  try {
    const c = await api.sftpGetConfig()
    form.value = {
      port: c.port,
      username: c.username,
      password: '',
      rootDir: c.rootDir || '',
      authorizedKeysPath: c.authorizedKeysPath || '',
    }
  } catch {
    /* 服务未启动时保持表单现状 */
  }
}

// ------------------------------------------------------------ 文件浏览

function fullPath(row: SftpFileJson): string {
  const base = currentPath.value.endsWith('/') ? currentPath.value : currentPath.value + '/'
  return base + row.name
}

async function loadFiles() {
  try {
    const page = await api.sftpFiles(currentPath.value)
    currentPath.value = page.path
    fileEntries.value = page.entries
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

function openFileEntry(row: SftpFileJson) {
  if (!row.dir) return
  currentPath.value = fullPath(row)
  loadFiles()
}

function goFilePath(index: number) {
  currentPath.value = '/' + pathSegments.value.slice(0, index).join('/')
  loadFiles()
}

function goFileUp() {
  if (!canGoUp.value) return
  currentPath.value = '/' + pathSegments.value.slice(0, -1).join('/')
  loadFiles()
}

async function downloadFile(row: SftpFileJson) {
  downloading.value = row.name
  try {
    const resp = await fetch(`/admin/api/sftp/files/download?path=${encodeURIComponent(fullPath(row))}`)
    if (!resp.ok) {
      let msg = `HTTP ${resp.status}`
      try {
        const body = await resp.json()
        if (body && body.error) msg = body.error
      } catch {
        /* not json */
      }
      throw new Error(msg)
    }
    const blob = await resp.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = row.name
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
    ElNotification.success({ title: '已下载', message: `${row.name}（${fmtSize(blob.size)}）` })
  } catch (e) {
    ElMessage.error(`下载失败: ${(e as Error).message}`)
  } finally {
    downloading.value = ''
  }
}

function removeFile(row: SftpFileJson) {
  api
    .sftpFileDelete(fullPath(row))
    .then((r) => {
      ElMessage.success(`已删除 ${row.name}${r.entries > 1 ? `（含 ${r.entries} 个条目）` : ''}`)
      loadFiles()
    })
    .catch((e) => ElMessage.error((e as Error).message))
}

// ------------------------------------------------------------ 连接方式 / 服务配置

function copyAddr() {
  copyToClipboard(`sftp://${status.value.username || 'devhelper'}@${host}:${status.value.port}`)
}

function copyCmd() {
  copyToClipboard(`sftp -P ${status.value.port} ${status.value.username || 'devhelper'}@${host}`)
}

function copyToClipboard(text: string) {
  navigator.clipboard
    .writeText(text)
    .then(() => ElMessage.success('已复制'))
    .catch(() => ElMessage.warning('复制失败，请手动选择复制'))
}

async function saveConfig() {
  const f = form.value
  if (!f.username.trim()) {
    ElMessage.warning('用户名必填')
    return
  }
  if (!f.password && !status.value.hasPassword) {
    ElMessage.warning('密码必填（已存密码留空可保留）')
    return
  }
  saving.value = true
  try {
    await api.sftpSaveConfig({ ...f, password: f.password || '' })
    ElMessage.success('配置已保存，服务已按新配置重启')
    await refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    saving.value = false
  }
}

async function startServer() {
  starting.value = true
  try {
    await api.sftpStart()
    ElMessage.success('服务端已启动')
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    starting.value = false
  }
}

async function stopServer() {
  stopping.value = true
  try {
    await api.sftpStop()
    ElMessage.success('服务端已停止')
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    stopping.value = false
  }
}

async function restartServer() {
  restarting.value = true
  try {
    await api.sftpRestart()
    ElMessage.success('服务端已重启')
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    restarting.value = false
  }
}

let timer: ReturnType<typeof setInterval> | undefined

onMounted(() => {
  refreshAll()
  loadFiles()
  timer = setInterval(() => {
    if (autoRefresh.value) {
      refreshAll()
      if (tab.value === 'files') loadFiles()
    }
  }, 5000)
})
onBeforeUnmount(() => clearInterval(timer))
</script>

<style scoped>
.sftp-layout {
  min-height: 100vh;
  background: #f5f7fa;
}
.sftp-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #fff;
  border-bottom: 1px solid #e4e7ed;
}
.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 10px;
}
.logo {
  font-size: 20px;
  font-weight: 600;
  color: #1f2d3d;
}
.sub {
  color: #909399;
  font-size: 13px;
}
.down-alert {
  margin-bottom: 12px;
}
.info-card {
  margin-bottom: 12px;
}
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.connect-lines {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.line {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.label {
  color: #909399;
  width: 110px;
  font-size: 13px;
  flex-shrink: 0;
}
.value {
  color: #1f2d3d;
  font-size: 14px;
}
code.value {
  background: #f4f4f5;
  padding: 2px 8px;
  border-radius: 3px;
  font-family: Consolas, monospace;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 12px 0;
  flex-wrap: wrap;
}
.breadcrumb {
  font-size: 14px;
}
.crumb {
  cursor: pointer;
  color: #409eff;
}
.crumb.current {
  color: #1f2d3d;
  font-weight: 600;
  cursor: default;
}
.sep {
  color: #c0c4cc;
  margin: 0 4px;
}
.entry-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.entry-name.dir {
  cursor: pointer;
  color: #409eff;
}
.hint {
  color: #909399;
  font-size: 12px;
}
.config-form .short-input {
  width: 260px;
}
.config-form .long-input {
  width: 480px;
}
</style>

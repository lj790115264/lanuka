<template>
  <el-container class="layout">
    <el-header class="header">
      <div class="brand">
        <el-button :icon="Back" circle plain size="small" title="返回模块首页" @click="goHome" />
        <span class="logo">DevHelper · 消息队列</span>
        <span class="sub">RocketMQ 兼容内存 Broker</span>
      </div>
      <div class="tools">
        <el-switch v-model="autoRefresh" active-text="自动刷新(5s)" />
        <el-button :icon="Refresh" circle title="立即刷新" @click="refreshAll()" />
      </div>
    </el-header>

    <el-main>
      <el-alert v-if="!started" type="error" :closable="false" title="MQ 模块未运行（未启用或端口被占用），请检查服务端日志" class="warn" />

      <el-row :gutter="12" class="stat-row" v-if="status">
        <el-col :span="8">
          <el-card shadow="never" class="stat">
            <div class="stat-label">NameServer 地址（客户端直连）</div>
            <div class="copy-row">
              <code class="ns-addr">{{ nameserverAddr }}</code>
              <el-button
                :icon="DocumentCopy"
                circle
                plain
                size="small"
                title="复制 NameServer 地址"
                :disabled="!status?.nameserverPort"
                @click="copyText(nameserverAddr, '已复制 NameServer 地址')"
              />
            </div>
            <div class="attr-row">
              <span>Broker {{ status.brokerAddress ?? '-' }} · rocketmq-client 直连可用</span>
              <el-button
                link
                type="primary"
                size="small"
                :disabled="!status?.nameserverPort"
                @click="copyText(clientYaml, '已复制客户端配置')"
              >
                复制客户端配置
              </el-button>
            </div>
          </el-card>
        </el-col>
        <el-col :span="8">
          <el-card shadow="never" class="stat">
            <div class="stat-label">Topic 数</div>
            <div class="stat-value-sm">{{ topics.length }}</div>
          </el-card>
        </el-col>
        <el-col :span="8">
          <el-card shadow="never" class="stat">
            <div class="stat-label">保留消息 / 消费组</div>
            <div class="stat-value-sm">
              {{ status.retainedMessages ?? 0 }}
              <span class="stat-attr">/ {{ status.consumerGroupCount ?? 0 }}</span>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <el-alert
        v-if="started"
        type="info"
        :closable="false"
        class="warn"
        title="纯内存队列：Topic/消息/位点重启后清空；每队列最多保留 10000 条（自动丢最旧）。客户端把 nameserver 指到本机 {{ status.nameserverPort }} 即可收发。"
      />

      <div class="toolbar">
        <el-input
          v-model="filter"
          placeholder="实时筛选 Topic / 消费组"
          clearable
          style="width: 300px"
          :prefix-icon="Search"
        />
        <el-button type="primary" :icon="Plus" :disabled="!started" @click="openSend">发送消息</el-button>
        <span class="hint">手动发送走与 rocketmq-client 相同的入队路径，订阅方会正常收到</span>
      </div>

      <!-- topics -->
      <el-table :data="filteredTopics" v-loading="loading" row-key="name" stripe>
        <el-table-column label="Topic" min-width="200">
          <template #default="{ row }"><b>{{ row.name }}</b></template>
        </el-table-column>
        <el-table-column label="队列数" width="80" prop="queueCount" />
        <el-table-column label="保留消息" width="100" prop="retained" />
        <el-table-column label="积压" width="100">
          <template #default="{ row }">
            <el-tag :type="row.backlog > 0 ? 'warning' : 'success'" size="small">{{ row.backlog }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="队列位点" min-width="260">
          <template #default="{ row }">
            <span class="qoffsets">
              <el-tag v-for="q in row.queues" :key="q.queueId" size="small" type="info" effect="plain" class="ml4">
                q{{ q.queueId }}: {{ q.minOffset }}~{{ q.maxOffset }} ({{ q.retained }})
              </el-tag>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="消费组积压" min-width="160">
          <template #default="{ row }">
            <span v-if="!row.consumerGroups.length" class="dim">-</span>
            <el-tag v-for="g in row.consumerGroups" :key="g.group" size="small" class="ml4" type="warning" effect="plain">
              {{ g.group }}: {{ g.backlog }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openMessages(row)">查看消息</el-button>
            <el-popconfirm
              title="清空该 Topic 所有消息？"
              confirm-button-text="清空"
              cancel-button-text="取消"
              @confirm="clearTopic(row.name)"
            >
              <template #reference>
                <el-button size="small" type="danger" plain class="ml4">清空</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>

      <!-- consumers -->
      <h3 class="section-title">消费组</h3>
      <el-table :data="filteredConsumers" row-key="group" stripe>
        <el-table-column label="消费组" min-width="180" prop="group" />
        <el-table-column label="客户端" min-width="220">
          <template #default="{ row }">
            <el-tag v-for="c in row.clientIds" :key="c" size="small" type="info" class="ml4">{{ c }}</el-tag>
            <span v-if="!row.clientIds.length" class="dim">无在线客户端</span>
          </template>
        </el-table-column>
        <el-table-column label="订阅" min-width="200">
          <template #default="{ row }">
            <el-tag v-for="(sub, topic) in row.subscriptions" :key="topic" size="small" class="ml4" effect="plain">
              {{ topic }} ({{ sub }})
            </el-tag>
            <span v-if="!Object.keys(row.subscriptions).length" class="dim">-</span>
          </template>
        </el-table-column>
        <el-table-column label="已提交位点" min-width="260">
          <template #default="{ row }">
            <div v-for="(queues, topic) in row.committedOffsets" :key="topic" class="dim">
              {{ topic }}: {{ JSON.stringify(queues) }}
            </div>
            <span v-if="!Object.keys(row.committedOffsets).length" class="dim">-</span>
          </template>
        </el-table-column>
      </el-table>
    </el-main>

    <!-- send dialog -->
    <el-dialog v-model="sendVisible" title="发送消息" width="640px" :close-on-click-modal="false">
      <el-form :model="sendForm" label-width="90px">
        <el-form-item label="Topic" required>
          <el-input v-model="sendForm.topic" placeholder="如 dev-demo-topic（新 topic 自动创建）" />
        </el-form-item>
        <el-form-item label="TAG">
          <el-input v-model="sendForm.tag" placeholder="可选" />
        </el-form-item>
        <el-form-item label="KEY">
          <el-input v-model="sendForm.key" placeholder="可选" />
        </el-form-item>
        <el-form-item label="队列">
          <el-input-number v-model="sendForm.queueId" :min="-1" :max="7" controls-position="right" />
          <span class="hint ml8">-1 = 自动轮询选队</span>
        </el-form-item>
        <el-form-item label="消息体" required>
          <el-input v-model="sendForm.body" type="textarea" :rows="5" placeholder="消息内容（UTF-8 文本）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="sendVisible = false">取消</el-button>
        <el-button type="primary" :loading="sending" @click="doSend">发送</el-button>
      </template>
    </el-dialog>

    <!-- messages dialog -->
    <el-dialog v-model="msgVisible" :title="`消息查看 - ${msgTopic} / 队列 ${msgQueueId}`" width="900px">
      <el-table :data="messages" v-loading="msgLoading" size="small" max-height="480">
        <el-table-column label="队列位点" width="90" prop="queueOffset" />
        <el-table-column label="TAG" width="100" prop="tags" />
        <el-table-column label="msgId" width="300" prop="msgId" show-overflow-tooltip />
        <el-table-column label="消息体" min-width="300">
          <template #default="{ row }">
            <span class="msgbody">{{ row.body }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-popconfirm
              title="重置消费位点：订阅方将重新消费该队列此消息起的所有消息（不新增消息）？"
              confirm-button-text="重新推送"
              cancel-button-text="取消"
              width="300"
              @confirm="redeliver(row)"
            >
              <template #reference>
                <el-button size="small" type="warning" plain>重新推送</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { Back, DocumentCopy, Plus, Refresh, Search } from '@element-plus/icons-vue'
import {
  api,
  type MqConsumerJson,
  type MqMessageJson,
  type MqStatusJson,
  type MqTopicJson,
} from './types'

const started = ref(true)
const status = ref<MqStatusJson | null>(null)
const topics = ref<MqTopicJson[]>([])
const consumers = ref<MqConsumerJson[]>([])
const loading = ref(false)
const autoRefresh = ref(true)
const filter = ref('')
let timer: ReturnType<typeof setInterval> | undefined

/** 实时筛选：匹配 Topic 名，或该 Topic 下的消费组名 */
const filteredTopics = computed(() => {
  const f = filter.value.trim().toLowerCase()
  if (!f) return topics.value
  return topics.value.filter(
    (t) =>
      t.name.toLowerCase().includes(f) ||
      t.consumerGroups.some((g) => g.group.toLowerCase().includes(f)),
  )
})

/** 实时筛选：匹配消费组名或其订阅的 Topic 名 */
const filteredConsumers = computed(() => {
  const f = filter.value.trim().toLowerCase()
  if (!f) return consumers.value
  return consumers.value.filter(
    (c) =>
      c.group.toLowerCase().includes(f) ||
      Object.keys(c.subscriptions).some((t) => t.toLowerCase().includes(f)),
  )
})

const sendVisible = ref(false)
const sending = ref(false)
const sendForm = reactive({ topic: '', tag: '', key: '', queueId: -1, body: '' })

/** NameServer 地址：rocketmq-client / rocketmq-spring 直连此地址即可收发 */
const nameserverAddr = computed(() =>
  status.value?.nameserverPort ? `localhost:${status.value.nameserverPort}` : '-',
)

/** rocketmq-spring-boot-starter 的客户端配置片段，便于贴进业务工程 */
const clientYaml = computed(() =>
  status.value?.nameserverPort ? `rocketmq:\n  name-server: ${nameserverAddr.value}` : '',
)

/** 复制文本到剪贴板，非安全上下文（http 远程访问）时降级 execCommand */
async function copyText(text: string, tip: string) {
  if (!text || text === '-') return
  try {
    await navigator.clipboard.writeText(text)
  } catch {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    document.execCommand('copy')
    document.body.removeChild(ta)
  }
  ElMessage.success(tip)
}

const msgVisible = ref(false)
const msgLoading = ref(false)
const msgTopic = ref('')
const msgQueueId = ref(0)
const messages = ref<MqMessageJson[]>([])

async function refreshAll() {
  loading.value = true
  try {
    status.value = await api.mqStatus()
    started.value = !!status.value.started
    if (started.value) {
      topics.value = await api.mqTopics()
      consumers.value = await api.mqConsumers()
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
    if (autoRefresh.value) refreshAll()
  }, 5000)
})
onBeforeUnmount(() => clearInterval(timer))

function goHome() {
  location.hash = '#/'
}

function openSend() {
  if (!sendForm.topic) {
    const existing = topics.value.filter((t) => !t.name.startsWith('%'))
    if (existing.length) {
      sendForm.topic = existing[0].name
    }
  }
  sendVisible.value = true
}

async function doSend() {
  if (!sendForm.topic.trim()) {
    ElMessage.warning('Topic 不能为空')
    return
  }
  sending.value = true
  try {
    const r = await api.mqSend({
      topic: sendForm.topic.trim(),
      tag: sendForm.tag.trim() || undefined,
      key: sendForm.key.trim() || undefined,
      body: sendForm.body,
      queueId: sendForm.queueId,
    })
    ElMessage.success(`已发送：${r.msgId} (队列 ${r.queueId} @ offset ${r.queueOffset})`)
    sendVisible.value = false
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    sending.value = false
  }
}

function openMessages(row: MqTopicJson) {
  msgTopic.value = row.name
  // 默认打开保留消息最多的队列，方便直接看到消息
  let best = 0
  let bestRetained = -1
  for (const q of row.queues) {
    if (q.retained > bestRetained) {
      bestRetained = q.retained
      best = q.queueId
    }
  }
  msgQueueId.value = best
  msgVisible.value = true
  loadMessages()
}

async function loadMessages() {
  msgLoading.value = true
  try {
    messages.value = await api.mqMessages(msgTopic.value, msgQueueId.value, 50)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    msgLoading.value = false
  }
}

async function clearTopic(topic: string) {
  try {
    await api.mqClearTopic(topic)
    ElMessage.success(`已清空 ${topic}`)
    refreshAll()
  } catch (e) {
    ElMessage.error((e as Error).message)
  }
}

/** 重新推送单条消息：重置消费位点，订阅方回退重新消费（队列内不新增消息） */
async function redeliver(row: MqMessageJson) {
  try {
    const r = await api.mqRedeliver({
      topic: msgTopic.value,
      queueId: msgQueueId.value,
      queueOffset: row.queueOffset,
    })
    ElMessage.success(
      `位点已重置到 ${r.queueId} 号队列 offset ${r.resetToOffset}，${r.affectedConsumerGroups} 个消费组将重新消费`,
    )
    loadMessages()
    refreshAll()
  } catch (e) {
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
}
.copy-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
}
.ns-addr {
  font-size: 18px;
  font-weight: 600;
  font-family: Consolas, monospace;
}
.attr-row {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 6px;
  font-size: 12px;
  color: #909399;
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
.qoffsets {
  line-height: 2;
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
</style>

<template>
  <el-container class="home-layout">
    <el-main>
      <div class="hero">
        <h1 class="logo">DevHelper</h1>
        <p class="sub">开发辅助工具箱 · 点击模块进入</p>
      </div>

      <el-row :gutter="16">
        <el-col :span="8" v-for="m in modules" :key="m.id">
          <el-card
            shadow="hover"
            class="module-card"
            :class="{ disabled: !m.available }"
            @click="m.available && $emit('open', m.id)"
          >
            <div class="card-head">
              <el-icon :size="30" :color="m.color"><component :is="m.icon" /></el-icon>
              <el-tag v-if="m.available" type="success" size="small">{{ m.status }}</el-tag>
              <el-tag v-else type="info" size="small" effect="plain">规划中</el-tag>
            </div>
            <h3 class="card-title">{{ m.title }}</h3>
            <p class="card-desc">{{ m.desc }}</p>
            <p v-if="m.available && m.metrics" class="card-metrics">{{ m.metrics }}</p>
          </el-card>
        </el-col>
      </el-row>
    </el-main>
  </el-container>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import {
  Coin,
  Connection,
  DataAnalysis,
  Document,
  DocumentCopy,
  FolderOpened,
  MagicStick,
  Postcard,
  Tickets,
  Timer,
} from '@element-plus/icons-vue'
import { api } from './types'

const emit = defineEmits<{ open: [id: string] }>()

const modules = ref([
  {
    id: 'eureka',
    title: '注册中心',
    desc: 'Spring Cloud Eureka 兼容注册中心，支持手动录入服务地址',
    icon: Connection,
    color: '#409eff',
    available: true,
    status: '运行中',
    metrics: '',
  },
  {
    id: 'mq',
    title: '消息队列',
    desc: 'RocketMQ 兼容内存 Broker，rocketmq-client 直连收发，支持手动发送',
    icon: Postcard,
    color: '#67c23a',
    available: true,
    status: '运行中',
    metrics: '',
  },
  {
    id: 'job',
    title: '任务调度',
    desc: 'XXL-Job 2.3.0 兼容手动调度中心，执行器自动注册，带参数手动触发',
    icon: Timer,
    color: '#e6a23c',
    available: true,
    status: '运行中',
    metrics: '',
  },
  {
    id: 'es',
    title: 'ES 服务端',
    desc: 'Elasticsearch 5.6 兼容本地服务端，rest-high-level-client 直连调试，支持从数据库全量同步',
    icon: Coin,
    color: '#f2c037',
    available: true,
    status: '运行中',
    metrics: '',
  },
  {
    id: 'http',
    title: 'HTTP 接口调试',
    desc: '快速发起 HTTP 请求、查看响应',
    icon: Document,
    color: '#e6a23c',
    available: false,
    status: '',
    metrics: '',
  },
  {
    id: 'json',
    title: 'JSON 工具',
    desc: '格式化、校验、结构化对比、转义反转义，纯浏览器本地处理',
    icon: DocumentCopy,
    color: '#9254de',
    available: true,
    status: '可用',
    metrics: '',
  },
  {
    id: 'sftp',
    title: 'SFTP 服务端',
    desc: '本地内嵌 SFTP 服务器，FileZilla / scp / 代码直连传文件，密码或公钥认证',
    icon: FolderOpened,
    color: '#13c2c2',
    available: true,
    status: '可用',
    metrics: '',
  },
  {
    id: 'db',
    title: '数据库查询',
    desc: '连接数据源执行只读查询',
    icon: DataAnalysis,
    color: '#f56c6c',
    available: false,
    status: '',
    metrics: '',
  },
  {
    id: 'regex',
    title: '正则测试',
    desc: '正则表达式在线调试',
    icon: MagicStick,
    color: '#909399',
    available: false,
    status: '',
    metrics: '',
  },
  {
    id: 'reserved',
    title: '更多模块',
    desc: '按需扩展的占位入口',
    icon: Tickets,
    color: '#c0c4cc',
    available: false,
    status: '',
    metrics: '',
  },
])

let timer: ReturnType<typeof setInterval> | undefined

async function refreshEurekaStatus() {
  try {
    const d = await api.overview()
    const m = modules.value.find((x) => x.id === 'eureka')!
    m.status = d.server.belowRenewThreshold ? '运行中(自保护)' : '运行中'
    m.metrics = `${d.totalInstances} 个实例 · ${d.apps.length} 个应用`
  } catch {
    const m = modules.value.find((x) => x.id === 'eureka')!
    m.status = '已停止'
    m.metrics = ''
  }
  try {
    const s = await api.mqStatus()
    const m = modules.value.find((x) => x.id === 'mq')!
    if (s.started) {
      m.status = s.retainedMessages && s.retainedMessages > 0 ? '运行中(有消息)' : '运行中'
      m.metrics = `${s.topicCount ?? 0} 个 Topic · ${s.retainedMessages ?? 0} 条消息`
    } else {
      m.status = '已停止'
      m.metrics = ''
    }
  } catch {
    const m = modules.value.find((x) => x.id === 'mq')!
    m.status = '已停止'
    m.metrics = ''
  }
  try {
    const s = await api.jobStatus()
    const m = modules.value.find((x) => x.id === 'job')!
    if (s.enabled) {
      m.status = s.appCount > 0 ? `运行中(${s.appCount} 个执行器)` : '运行中'
      m.metrics = `${s.appCount} 个应用 · ${s.addressCount} 个地址`
    } else {
      m.status = '已禁用'
      m.metrics = ''
    }
  } catch {
    const m = modules.value.find((x) => x.id === 'job')!
    m.status = '已停止'
    m.metrics = ''
  }
  try {
    const s = await api.esStatus()
    const m = modules.value.find((x) => x.id === 'es')!
    if (s.started) {
      m.status = '运行中'
      m.metrics = `${s.indexCount} 个索引 · ${s.docCount} 个文档 · 端口 ${s.httpPort}`
    } else {
      m.status = s.enabled ? '已停止' : '已禁用'
      m.metrics = ''
    }
  } catch {
    const m = modules.value.find((x) => x.id === 'es')!
    m.status = '已停止'
    m.metrics = ''
  }
  try {
    const s = await api.sftpStatus()
    const m = modules.value.find((x) => x.id === 'sftp')!
    if (!s.enabled) {
      m.status = '已禁用'
      m.metrics = ''
    } else if (s.started) {
      m.status = '运行中'
      m.metrics = `端口 ${s.port} · ${s.liveSessions} 个会话`
    } else {
      m.status = '已停止'
      m.metrics = ''
    }
  } catch {
    const m = modules.value.find((x) => x.id === 'sftp')!
    m.status = '已停止'
    m.metrics = ''
  }
}

onMounted(() => {
  refreshEurekaStatus()
  timer = setInterval(refreshEurekaStatus, 10000)
})
onBeforeUnmount(() => clearInterval(timer))
</script>

<style scoped>
.home-layout {
  min-height: 100vh;
  background: #f5f7fa;
}
.hero {
  text-align: center;
  padding: 48px 0 40px;
}
.logo {
  margin: 0;
  font-size: 40px;
  letter-spacing: 1px;
  color: #1f2d3d;
}
.sub {
  color: #909399;
  margin: 10px 0 0;
}
.module-card {
  margin-bottom: 16px;
  cursor: pointer;
  min-height: 170px;
  transition: transform 0.15s;
}
.module-card:hover {
  transform: translateY(-3px);
}
.module-card.disabled {
  cursor: not-allowed;
  opacity: 0.6;
}
.module-card.disabled:hover {
  transform: none;
}
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.card-title {
  margin: 14px 0 6px;
}
.card-desc {
  color: #909399;
  font-size: 13px;
  margin: 0;
  min-height: 36px;
}
.card-metrics {
  color: #409eff;
  font-size: 12px;
  margin: 8px 0 0;
}
</style>

<template>
  <el-dialog
    v-model="visible"
    :title="editMode ? '编辑手动服务' : '新增手动服务'"
    width="560px"
    :close-on-click-modal="false"
  >
    <el-form :model="form" label-width="110px">
      <el-form-item label="服务名 App" required>
        <el-input
          v-model="form.appName"
          :disabled="editMode"
          placeholder="如 MYSERVICE（自动转大写）"
          maxlength="100"
        />
      </el-form-item>
      <el-form-item label="IP 地址" required>
        <el-input v-model="form.ipAddr" placeholder="如 10.0.0.5" />
      </el-form-item>
      <el-form-item label="端口" required>
        <el-input-number v-model="form.port" :min="1" :max="65535" controls-position="right" />
      </el-form-item>
      <el-form-item label="HTTPS 端口">
        <el-input-number
          v-model="form.securePort"
          :min="1"
          :max="65535"
          controls-position="right"
          placeholder="可选"
        />
        <span class="hint">留空表示不提供 HTTPS</span>
      </el-form-item>
      <el-form-item label="实例 ID">
        <el-input v-model="form.instanceId" :disabled="editMode" placeholder="缺省为 APP:IP:PORT" />
      </el-form-item>
      <el-form-item label="主机名">
        <el-input v-model="form.hostName" placeholder="缺省为 IP 地址" />
      </el-form-item>
      <el-form-item label="VIP 地址">
        <el-input v-model="form.vipAddress" placeholder="缺省为服务名小写（客户端按此发现）" />
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="form.status" style="width: 200px">
          <el-option v-for="s in statuses" :key="s" :label="s" :value="s" />
        </el-select>
      </el-form-item>
      <el-form-item label="元数据">
        <el-input
          v-model="metadataText"
          type="textarea"
          :rows="3"
          placeholder="每行一条，格式 key=value"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, type ManualDefinition } from './types'

const statuses = ['UP', 'DOWN', 'STARTING', 'OUT_OF_SERVICE']

const visible = ref(false)
const editMode = ref(false)
const saving = ref(false)
const metadataText = ref('')

const form = reactive({
  appName: '',
  ipAddr: '',
  port: 8080,
  securePort: undefined as number | undefined,
  instanceId: '',
  hostName: '',
  vipAddress: '',
  status: 'UP',
})

let editingKey = ''

const emit = defineEmits<{ saved: [] }>()

function open(existing?: ManualDefinition) {
  editMode.value = !!existing
  editingKey = existing ? `${existing.appName}/${existing.instanceId}` : ''
  form.appName = existing?.appName ?? ''
  form.ipAddr = existing?.ipAddr ?? ''
  form.port = existing?.port ?? 8080
  form.securePort = existing?.securePort ?? undefined
  form.instanceId = existing?.instanceId ?? ''
  form.hostName = existing?.hostName ?? ''
  form.vipAddress = existing?.vipAddress ?? ''
  form.status = existing?.status ?? 'UP'
  metadataText.value = Object.entries(existing?.metadata ?? {})
    .map(([k, v]) => `${k}=${v}`)
    .join('\n')
  visible.value = true
}
defineExpose({ open })

function parseMetadata(text: string): Record<string, string> {
  const map: Record<string, string> = {}
  for (const line of text.split('\n')) {
    const t = line.trim()
    if (!t) continue
    const eq = t.indexOf('=')
    if (eq > 0) map[t.slice(0, eq).trim()] = t.slice(eq + 1).trim()
  }
  return map
}

async function submit() {
  if (!form.appName.trim()) return ElMessage.warning('服务名不能为空')
  if (!form.ipAddr.trim()) return ElMessage.warning('IP 地址不能为空')
  saving.value = true
  try {
    const payload: Partial<ManualDefinition> = {
      appName: form.appName.trim(),
      ipAddr: form.ipAddr.trim(),
      port: form.port,
      securePort: form.securePort ?? null,
      status: form.status,
      metadata: parseMetadata(metadataText.value),
    }
    if (!editMode.value) {
      if (form.instanceId.trim()) payload.instanceId = form.instanceId.trim()
      if (form.hostName.trim()) payload.hostName = form.hostName.trim()
      if (form.vipAddress.trim()) payload.vipAddress = form.vipAddress.trim()
      await api.addManual(payload)
      ElMessage.success('手动服务已添加并注册')
    } else {
      payload.hostName = form.hostName.trim()
      payload.vipAddress = form.vipAddress.trim()
      await api.updateManual(editingKey.split('/')[0], editingKey.split('/')[1], payload)
      ElMessage.success('手动服务已更新')
    }
    visible.value = false
    emit('saved')
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    saving.value = false
  }
}
</script>

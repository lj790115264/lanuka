export interface LeaseInfoJson {
  renewalIntervalInSecs: number
  durationInSecs: number
  registrationTimestamp: number
  lastRenewalTimestamp: number
  evictionTimestamp: number
  serviceUpTimestamp: number
}

export interface InstanceJson {
  appName: string
  instanceId: string
  hostName: string
  ipAddr: string
  port: number
  status: string
  overriddenStatus: string
  vipAddress: string
  manual: boolean
  metadata: Record<string, string>
  lastDirtyTimestamp: number
  lastUpdatedTimestamp: number
  leaseInfo?: LeaseInfoJson
}

export interface AppJson {
  name: string
  manual: boolean
  instances: InstanceJson[]
}

export interface OverviewJson {
  server: {
    startTime: number
    uptimeMs: number
    renewsLastMin: number
    renewalThreshold: number
    selfPreservationEnabled: boolean
    belowRenewThreshold: boolean
  }
  apps: AppJson[]
  totalInstances: number
}

export interface ManualDefinition {
  appName: string
  instanceId: string
  hostName: string
  ipAddr: string
  port: number
  securePort?: number | null
  vipAddress: string
  status: string
  metadata: Record<string, string>
}

export interface MqStatusJson {
  enabled: boolean
  started: boolean
  nameserverPort?: number
  brokerPort?: number
  brokerName?: string
  brokerAddress?: string
  topicCount?: number
  retainedMessages?: number
  consumerGroupCount?: number
}

export interface MqQueueJson {
  queueId: number
  minOffset: number
  maxOffset: number
  retained: number
}

export interface MqGroupOffsetJson {
  group: string
  queues: { queueId: number; committed: number; maxOffset: number; backlog: number }[]
  backlog: number
}

export interface MqTopicJson {
  name: string
  queueCount: number
  queues: MqQueueJson[]
  retained: number
  consumerGroups: MqGroupOffsetJson[]
  backlog: number
}

export interface MqMessageJson {
  queueOffset: number
  msgId: string
  tags?: string
  keys?: string
  bornTimestamp: number
  bodyBytes: number
  body: string
  properties: Record<string, string>
}

export interface MqConsumerJson {
  group: string
  clientIds: string[]
  subscriptions: Record<string, string>
  committedOffsets: Record<string, Record<string, number>>
}

export interface JobStatusJson {
  enabled: boolean
  appCount: number
  addressCount: number
  todayTriggers: number
  todaySuccess: number
  todayFailed: number
}

export interface JobAddressJson {
  address: string
  lastHeartbeat: number
  alive: boolean
}

export interface JobAppJson {
  appname: string
  addresses: JobAddressJson[]
}

export type JobLogStatus = 'running' | 'success' | 'failed' | 'trigger-failed'

export interface JobLogJson {
  logId: number
  appname: string
  address: string
  executorHandler: string
  executorParams: string
  blockStrategy: string
  executorTimeout: number
  glueType: string
  triggerTime: number
  triggerCode: number
  triggerMsg: string
  handleTime: number
  handleCode: number
  handleMsg: string
  status: JobLogStatus
}

export interface JobLogDetailJson {
  logId: number
  fromLineNum: number
  toLineNum: number
  logContent: string
  isEnd: boolean
  ended: boolean
  handleCode: number
  handleMsg: string
  /** 本地 Groovy 任务专用：随 log-detail 回传源码，供“重试”回填 */
  glueSource?: string
}

// ------------------------------------------------------------- CLI module

export interface CliInstanceJson {
  instanceId: string
  ipAddr: string
  port: number
  status: string
  address: string
}

export interface CliAppJson {
  appname: string
  instances: CliInstanceJson[]
}

export interface CliInvokeResult {
  app: string
  instanceId: string
  address: string
  method: string
  path: string
  status: number
  contentType?: string
  body: string
  truncated: boolean
  durationMs: number
}

// ------------------------------------------------------------- ES module

export interface EsStatusJson {
  enabled: boolean
  started: boolean
  httpPort: number
  clusterName: string
  indexCount: number
  docCount: number
  syncRunning: boolean
}

export interface EsIndexJson {
  name: string
  docCount: number
  createdAt: number
  types: string[]
}

export interface EsIndexDetailJson {
  name: string
  docCount: number
  createdAt: number
  settings: Record<string, unknown>
  mappings: Record<string, unknown>
}

export interface EsDocsPageJson {
  total: number
  from: number
  docs: { _id: string; _type: string; _version: number; _source: Record<string, unknown> }[]
}

export interface EsDatasourceJson {
  id: string
  type: string
  name: string
  jdbcUrl: string
  username: string
  createdAt: number
}

export interface EsTaskJson {
  id: string
  name: string
  taskType: string
  tableName: string
  whereClause: string
  datasourceId: string
  datasourceName: string
  sql: string
  targetIndex: string
  targetType: string
  idColumn: string
  fieldMapping: Record<string, string>
  lowercaseFields: boolean
  clearBeforeRun: boolean
  createdAt: number
}

export interface EsRunJson {
  id: string
  taskId: string
  taskName: string
  startTime: number
  endTime: number
  status: string
  synced: number
  error?: string
}

// ------------------------------------------------------------- SFTP module

/** 内嵌 SFTP 服务端状态（enabled=false 时仅有 enabled 字段） */
export interface SftpStatusJson {
  enabled: boolean
  started: boolean
  port: number
  username: string
  rootDir: string
  authorizedKeysPath: string
  hasPassword: boolean
  liveSessions: number
  error?: string
}

/** 服务端运行时配置；password 留空表示保持已存密码 */
export interface SftpConfigJson {
  port: number
  username: string
  rootDir: string
  authorizedKeysPath: string
}

export interface SftpConfigInput {
  port: number
  username: string
  password: string
  rootDir: string
  authorizedKeysPath: string
}

/** SFTP 根目录内的文件/目录条目 */
export interface SftpFileJson {
  name: string
  dir: boolean
  size: number
  mtime: number
}

export interface SftpFileListJson {
  /** 归一化后的路径，根目录为 "/"，子目录形如 "/logs" */
  path: string
  entries: SftpFileJson[]
}

async function handle<T>(resp: Response): Promise<T> {
  if (!resp.ok) {
    let msg = `HTTP ${resp.status}`
    try {
      const body = await resp.json()
      if (body && body.error) msg = body.error
    } catch {
      /* body not json - keep status text */
    }
    throw new Error(msg)
  }
  return resp.json() as Promise<T>
}

export const api = {
  overview: () => fetch('/admin/api/overview').then((r) => handle<OverviewJson>(r)),

  addManual: (def: Partial<ManualDefinition>) =>
    fetch('/admin/api/manual', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<ManualDefinition>(r)),

  updateManual: (appName: string, instanceId: string, def: Partial<ManualDefinition>) =>
    fetch(`/admin/api/manual/${encodeURIComponent(appName)}/${encodeURIComponent(instanceId)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<ManualDefinition>(r)),

  deleteManual: (appName: string, instanceId: string) =>
    fetch(`/admin/api/manual/${encodeURIComponent(appName)}/${encodeURIComponent(instanceId)}`, {
      method: 'DELETE',
    }).then((r) => handle<ManualDefinition>(r)),

  setStatus: (appName: string, instanceId: string, value: string) =>
    fetch(
      `/admin/api/instance/${encodeURIComponent(appName)}/${encodeURIComponent(instanceId)}/status?value=${encodeURIComponent(value)}`,
      { method: 'POST' },
    ).then((r) => handle<{ status: string }>(r)),

  clearStatusOverride: (appName: string, instanceId: string, restoreTo: string) =>
    fetch(
      `/admin/api/instance/${encodeURIComponent(appName)}/${encodeURIComponent(instanceId)}/status?value=${encodeURIComponent(restoreTo)}`,
      { method: 'DELETE' },
    ).then((r) => handle<{ status: string }>(r)),

  mqStatus: () => fetch('/admin/api/mq/status').then((r) => handle<MqStatusJson>(r)),

  mqTopics: () => fetch('/admin/api/mq/topics').then((r) => handle<MqTopicJson[]>(r)),

  mqSend: (def: { topic: string; tag?: string; key?: string; body: string; queueId?: number }) =>
    fetch('/admin/api/mq/send', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<{ msgId: string; queueId: number; queueOffset: number }>(r)),

  mqMessages: (topic: string, queueId: number, limit = 20) =>
    fetch(
      `/admin/api/mq/messages?topic=${encodeURIComponent(topic)}&queueId=${queueId}&limit=${limit}`,
    ).then((r) => handle<MqMessageJson[]>(r)),

  mqConsumers: () => fetch('/admin/api/mq/consumers').then((r) => handle<MqConsumerJson[]>(r)),

  mqClearTopic: (topic: string) =>
    fetch(`/admin/api/mq/topics/${encodeURIComponent(topic)}`, { method: 'DELETE' }).then((r) =>
      handle<{ cleared: string }>(r),
    ),

  mqRedeliver: (def: { topic: string; queueId: number; queueOffset: number }) =>
    fetch('/admin/api/mq/redeliver', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) =>
      handle<{ topic: string; queueId: number; resetToOffset: number; affectedConsumerGroups: number }>(r),
    ),

  jobStatus: () => fetch('/admin/api/job/status').then((r) => handle<JobStatusJson>(r)),

  jobApps: () => fetch('/admin/api/job/apps').then((r) => handle<JobAppJson[]>(r)),

  jobTrigger: (def: {
    appname?: string
    address?: string
    executorHandler?: string
    executorParams?: string
    blockStrategy?: string
    timeoutSeconds?: number
    glueType?: string
    glueSource?: string
    local?: boolean
  }) =>
    fetch('/admin/api/job/trigger', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<JobLogJson>(r)),

  jobLogs: (limit = 200) => fetch(`/admin/api/job/logs?limit=${limit}`).then((r) => handle<JobLogJson[]>(r)),

  jobKill: (logId: number) =>
    fetch(`/admin/api/job/logs/${logId}/kill`, { method: 'POST' }).then((r) =>
      handle<{ logId: number; killed: boolean; msg?: string }>(r),
    ),

  jobLogDetail: (logId: number, fromLineNum = 1) =>
    fetch(`/admin/api/job/logs/${logId}/log-detail?fromLineNum=${fromLineNum}`).then((r) =>
      handle<JobLogDetailJson>(r),
    ),

  esStatus: () => fetch('/admin/api/es/status').then((r) => handle<EsStatusJson>(r)),

  esIndices: () => fetch('/admin/api/es/indices').then((r) => handle<EsIndexJson[]>(r)),

  esIndexDetail: (name: string) =>
    fetch(`/admin/api/es/indices/${encodeURIComponent(name)}`).then((r) => handle<EsIndexDetailJson>(r)),

  esCreateIndex: (name: string, settings: Record<string, unknown>, mappings: Record<string, unknown>) =>
    fetch(`/admin/api/es/indices/${encodeURIComponent(name)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ settings, mappings }),
    }).then((r) => handle<{ created: string }>(r)),

  esDeleteIndex: (name: string) =>
    fetch(`/admin/api/es/indices/${encodeURIComponent(name)}`, { method: 'DELETE' }).then((r) =>
      handle<{ deleted: string }>(r),
    ),

  esDocs: (name: string, from = 0, size = 20) =>
    fetch(
      `/admin/api/es/indices/${encodeURIComponent(name)}/docs?from=${from}&size=${size}`,
    ).then((r) => handle<EsDocsPageJson>(r)),

  esPutDoc: (name: string, id: string, source: Record<string, unknown>) =>
    fetch(`/admin/api/es/indices/${encodeURIComponent(name)}/docs/${encodeURIComponent(id)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(source),
    }).then((r) => handle<{ _id: string; _version: number; created: boolean }>(r)),

  esDeleteDoc: (name: string, id: string) =>
    fetch(`/admin/api/es/indices/${encodeURIComponent(name)}/docs/${encodeURIComponent(id)}`, {
      method: 'DELETE',
    }).then((r) => handle<{ _id: string; found: boolean }>(r)),

  esSearch: (name: string, body: Record<string, unknown>) =>
    fetch(`/admin/api/es/indices/${encodeURIComponent(name)}/search`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    }).then((r) => handle<Record<string, unknown>>(r)),

  esDatasources: () => fetch('/admin/api/es/sync/datasources').then((r) => handle<EsDatasourceJson[]>(r)),

  esSaveDatasource: (def: { type: string; name: string; jdbcUrl: string; username: string; password: string }) =>
    fetch('/admin/api/es/sync/datasources', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<{ id: string }>(r)),

  esUpdateDatasource: (
    id: string,
    def: { type: string; name: string; jdbcUrl: string; username: string; password: string },
  ) =>
    fetch(`/admin/api/es/sync/datasources/${encodeURIComponent(id)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<{ updated: string }>(r)),

  esDeleteDatasource: (id: string) =>
    fetch(`/admin/api/es/sync/datasources/${encodeURIComponent(id)}`, { method: 'DELETE' }).then((r) =>
      handle<{ deleted: string }>(r),
    ),

  esTestDatasource: (id: string) =>
    fetch(`/admin/api/es/sync/datasources/${encodeURIComponent(id)}/test`, { method: 'POST' }).then((r) =>
      handle<{ ok: boolean; message: string }>(r),
    ),

  esTasks: () => fetch('/admin/api/es/sync/tasks').then((r) => handle<EsTaskJson[]>(r)),

  esSaveTask: (def: Record<string, unknown>) =>
    fetch('/admin/api/es/sync/tasks', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<{ id: string }>(r)),

  esUpdateTask: (id: string, def: Record<string, unknown>) =>
    fetch(`/admin/api/es/sync/tasks/${encodeURIComponent(id)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<{ updated: string }>(r)),

  esDeleteTask: (id: string) =>
    fetch(`/admin/api/es/sync/tasks/${encodeURIComponent(id)}`, { method: 'DELETE' }).then((r) =>
      handle<{ deleted: string }>(r),
    ),

  esRunTask: (id: string) =>
    fetch(`/admin/api/es/sync/tasks/${encodeURIComponent(id)}/run`, { method: 'POST' }).then((r) =>
      handle<{ runId: string; status: string }>(r),
    ),

  esTableColumns: (datasourceId: string, tableName: string) =>
    fetch(`/admin/api/es/sync/datasources/${encodeURIComponent(datasourceId)}/table-columns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ tableName }),
    }).then((r) => handle<{ name: string; type: string }[]>(r)),

  esRuns: (limit = 20) => fetch(`/admin/api/es/sync/runs?limit=${limit}`).then((r) => handle<EsRunJson[]>(r)),

  cliApps: () => fetch('/admin/api/cli/apps').then((r) => handle<CliAppJson[]>(r)),

  cliInvoke: (def: {
    app: string
    instanceId?: string
    method?: string
    path: string
    headers?: Record<string, string>
    body?: string
    contentType?: string
    timeoutMs?: number
    /** raw=true 时按透明代理返回目标的 status/content-type/body（控制台不使用） */
    raw?: boolean
  }) =>
    fetch('/admin/api/cli/invoke', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<CliInvokeResult>(r)),

  // ----------------------------------------------------------- SFTP module

  sftpStatus: () => fetch('/admin/api/sftp/status').then((r) => handle<SftpStatusJson>(r)),

  sftpGetConfig: () => fetch('/admin/api/sftp/config').then((r) => handle<SftpConfigJson>(r)),

  /** 保存运行时配置（校验 + 持久化 + 自动重启监听）；password 留空 = 保持已存 */
  sftpSaveConfig: (def: SftpConfigInput) =>
    fetch('/admin/api/sftp/config', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(def),
    }).then((r) => handle<{ saved: boolean; started: boolean }>(r)),

  sftpStart: () =>
    fetch('/admin/api/sftp/start', { method: 'POST' }).then((r) => handle<{ started: boolean }>(r)),

  sftpStop: () =>
    fetch('/admin/api/sftp/stop', { method: 'POST' }).then((r) => handle<{ started: boolean }>(r)),

  sftpRestart: () =>
    fetch('/admin/api/sftp/restart', { method: 'POST' }).then((r) => handle<{ started: boolean }>(r)),

  /** 列 SFTP 根目录内容；path 相对根目录，空串 = 根目录 */
  sftpFiles: (path: string) =>
    fetch(`/admin/api/sftp/files?path=${encodeURIComponent(path)}`).then((r) => handle<SftpFileListJson>(r)),

  /** 删除根目录内的文件/目录（目录递归） */
  sftpFileDelete: (path: string) =>
    fetch(`/admin/api/sftp/files?path=${encodeURIComponent(path)}`, { method: 'DELETE' }).then((r) =>
      handle<{ deleted: string; entries: number }>(r),
    ),
}

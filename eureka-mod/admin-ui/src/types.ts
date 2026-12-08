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
    appname: string
    address?: string
    executorHandler: string
    executorParams?: string
    blockStrategy?: string
    timeoutSeconds?: number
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
}

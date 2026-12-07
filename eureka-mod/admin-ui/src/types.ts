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
}

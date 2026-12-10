<template>
  <ModuleHome v-if="view === 'home'" @open="openModule" />
  <EurekaConsole v-else-if="view === 'eureka'" />
  <MqConsole v-else-if="view === 'mq'" />
  <JobConsole v-else-if="view === 'job'" />
  <EsConsole v-else-if="view === 'es'" />
  <JsonConsole v-else-if="view === 'json'" />
  <SftpConsole v-else-if="view === 'sftp'" />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import ModuleHome from './ModuleHome.vue'
import EurekaConsole from './EurekaConsole.vue'
import MqConsole from './MqConsole.vue'
import JobConsole from './JobConsole.vue'
import EsConsole from './EsConsole.vue'
import JsonConsole from './JsonConsole.vue'
import SftpConsole from './SftpConsole.vue'

// Minimal hash routing: #/ = module home, #/<module> = module console.
const KNOWN = ['eureka', 'mq', 'job', 'es', 'json', 'sftp']
const view = ref(knownView(location.hash))

function knownView(hash: string): string {
  const name = hash.replace(/^#\//, '')
  return KNOWN.includes(name) ? name : 'home'
}

function onHashChange() {
  view.value = knownView(location.hash)
}

function openModule(id: string) {
  location.hash = '#/' + id
}

onMounted(() => window.addEventListener('hashchange', onHashChange))
onBeforeUnmount(() => window.removeEventListener('hashchange', onHashChange))
</script>

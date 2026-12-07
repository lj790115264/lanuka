<template>
  <ModuleHome v-if="view === 'home'" @open="openModule" />
  <EurekaConsole v-else-if="view === 'eureka'" />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import ModuleHome from './ModuleHome.vue'
import EurekaConsole from './EurekaConsole.vue'

// Minimal hash routing: #/ = module home, #/eureka = registry console.
const view = ref(location.hash.startsWith('#/eureka') ? 'eureka' : 'home')

function onHashChange() {
  view.value = location.hash.startsWith('#/eureka') ? 'eureka' : 'home'
}

function openModule(id: string) {
  location.hash = '#/' + id
}

onMounted(() => window.addEventListener('hashchange', onHashChange))
onBeforeUnmount(() => window.removeEventListener('hashchange', onHashChange))
</script>

<script setup lang="ts">
import { onActivated, onMounted } from 'vue';

interface Props {
  url: string;
}

defineProps<Props>();

onMounted(() => {
  if (import.meta.env.DEV) {
    console.log('iframe page mounted');
  }
});

onActivated(() => {
  if (import.meta.env.DEV) {
    console.log('iframe page activated');
  }
});
</script>

<template>
  <div class="h-full">
    <iframe id="iframePage" class="size-full" :src="url"></iframe>
  </div>
</template>

<style scoped></style>

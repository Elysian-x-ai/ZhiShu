<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { useAppStore } from '@/store/modules/app';
import ChatList from './modules/chat-list.vue';
import InputBox from './modules/input-box.vue';
import ConversationSidebar from './modules/conversation-sidebar.vue';
import ReferencePreviewPage from './modules/reference-preview-page.vue';

const route = useRoute();
const appStore = useAppStore();
const showReferencePreview = computed(() => route.query.preview === 'reference');
const sidebarCollapsed = ref(false);
const dateRange = ref<[number, number] | null>(null);

watch(
  () => appStore.isMobile,
  isMobile => {
    sidebarCollapsed.value = isMobile;
  },
  { immediate: true }
);
</script>

<template>
  <div v-if="showReferencePreview" class="h-full min-h-0">
    <ReferencePreviewPage />
  </div>
  <div v-else class="chat-workspace">
    <div
      v-if="!sidebarCollapsed"
      class="chat-workspace__backdrop"
      aria-hidden="true"
      @click="sidebarCollapsed = true"
    />
    <ConversationSidebar v-model:collapsed="sidebarCollapsed" v-model:date-range="dateRange" />
    <main class="chat-workspace__main">
      <header class="chat-workspace__header">
        <button
          v-if="sidebarCollapsed"
          class="chat-workspace__menu-button"
          type="button"
          aria-label="打开对话列表"
          @click="sidebarCollapsed = false"
        >
          <icon-material-symbols:left-panel-open-outline-rounded class="text-18px" />
        </button>
        <div class="min-w-0">
          <h1 class="chat-workspace__title">对话</h1>
          <p class="chat-workspace__subtitle">在知识库中查找答案</p>
        </div>
        <div class="chat-workspace__header-mark" aria-hidden="true">
          <icon-material-symbols:auto-awesome-rounded />
        </div>
      </header>
      <div class="chat-workspace__content">
        <ChatList :date-range="dateRange" />
        <InputBox />
      </div>
    </main>
  </div>
</template>

<style scoped>
.chat-workspace {
  position: relative;
  display: flex;
  min-height: 0;
  height: 100%;
  overflow: hidden;
  border: 1px solid rgb(var(--zhishu-border-color) / 0.8);
  border-radius: 16px;
  background: rgb(var(--zhishu-canvas-color));
  box-shadow: 0 8px 28px rgb(15 23 42 / 0.06);
}

.chat-workspace__main {
  position: relative;
  z-index: 1;
  display: flex;
  min-width: 0;
  min-height: 0;
  flex: 1;
  flex-direction: column;
  background: rgb(var(--card-color));
}

.chat-workspace__header {
  display: flex;
  min-height: 60px;
  align-items: center;
  gap: 12px;
  border-bottom: 1px solid rgb(var(--zhishu-border-color) / 0.8);
  padding: 10px 20px;
}

.chat-workspace__title {
  margin: 0;
  color: rgb(var(--text-color));
  font-size: 16px;
  font-weight: 650;
  line-height: 1.3;
}

.chat-workspace__subtitle {
  margin: 3px 0 0;
  color: rgb(var(--text-color-3));
  font-size: 12px;
  line-height: 1.3;
}

.chat-workspace__header-mark {
  display: inline-flex;
  width: 32px;
  height: 32px;
  align-items: center;
  justify-content: center;
  margin-left: auto;
  border-radius: 10px;
  background: rgb(var(--zhishu-primary-color) / 0.1);
  color: rgb(var(--zhishu-primary-color));
  font-size: 17px;
}

.chat-workspace__menu-button {
  display: inline-flex;
  width: 34px;
  height: 34px;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  border: 1px solid rgb(var(--zhishu-border-color));
  border-radius: 10px;
  background: rgb(var(--card-color));
  color: rgb(var(--text-color-2));
  transition: color 150ms ease, border-color 150ms ease, background-color 150ms ease;
}

.chat-workspace__menu-button:hover,
.chat-workspace__menu-button:focus-visible {
  border-color: rgb(var(--zhishu-primary-color) / 0.45);
  background: rgb(var(--zhishu-primary-color) / 0.06);
  color: rgb(var(--zhishu-primary-color));
  outline: none;
}

.chat-workspace__content {
  display: flex;
  min-height: 0;
  flex: 1;
  flex-direction: column;
}

.chat-workspace__backdrop {
  display: none;
}

@media (max-width: 720px) {
  .chat-workspace {
    border-radius: 12px;
  }

  .chat-workspace__header {
    min-height: 54px;
    padding: 8px 14px;
  }

  .chat-workspace__subtitle {
    display: none;
  }
}

@media (max-width: 560px) {
  .chat-workspace__backdrop {
    position: absolute;
    z-index: 8;
    display: block;
    inset: 0;
    background: rgb(15 23 42 / 0.28);
  }
}

@media (prefers-reduced-motion: reduce) {
  .chat-workspace__menu-button {
    transition: none;
  }
}
</style>

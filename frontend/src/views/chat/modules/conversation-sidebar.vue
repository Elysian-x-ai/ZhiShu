<script setup lang="ts">
defineOptions({
  name: 'ConversationSidebar'
});

const collapsed = defineModel<boolean>('collapsed', { default: false });
const dateRange = defineModel<[number, number] | null>('dateRange', { default: null });
const appStore = useAppStore();

const chatStore = useChatStore();
const { conversationId, sessionsLoading, filteredSessions, activeTab } = storeToRefs(chatStore);

onMounted(() => {
  chatStore.loadSessions();
});

function handleCollapse() {
  collapsed.value = true;
}

function handleNewChat() {
  chatStore.createNewSession();
  if (appStore.isMobile) collapsed.value = true;
}

function handleSelect(cid: string) {
  chatStore.switchSession(cid);
  if (appStore.isMobile) collapsed.value = true;
}

function handleArchive(cid: string) {
  chatStore.archiveSession(cid);
}

function handleUnarchive(cid: string) {
  chatStore.unarchiveSession(cid);
}

function setActiveTab(tab: 'active' | 'archived') {
  activeTab.value = tab;
}

function formatDate(dateStr?: string) {
  if (!dateStr) return '';
  const date = dayjs(dateStr);
  const now = dayjs();
  if (date.isSame(now, 'day')) {
    return date.format('HH:mm');
  }
  if (date.isSame(now, 'week')) {
    return date.format('ddd');
  }
  if (date.isSame(now, 'year')) {
    return date.format('MM-DD');
  }
  return date.format('YYYY-MM-DD');
}
</script>

<template>
  <div
    class="conversation-sidebar relative h-full shrink-0 flex flex-col overflow-hidden border-r border-#eef0f4 bg-#f8f9fb transition-[width] duration-200 ease-out dark:border-#ffffff0f dark:bg-#ffffff05"
    :class="collapsed ? 'conversation-sidebar--collapsed w-0 min-w-0 border-r-0' : 'w-[276px] min-w-[276px]'"
  >
    <div class="flex w-[276px] flex-1 flex-col overflow-hidden" :class="{ 'pointer-events-none invisible': collapsed }">
    <div class="flex items-center justify-between px-4 pt-4 pb-2">
      <div>
        <div class="text-15px font-650">对话</div>
        <div class="mt-1 text-11px color-#999">管理你的知识问答</div>
      </div>
      <div class="flex items-center gap-1">
        <NButton
          type="primary"
          size="small"
          secondary
          @click="handleNewChat"
        >
          <template #icon>
            <icon-material-symbols:add-rounded />
          </template>
          新对话
        </NButton>
        <NButton text size="tiny" @click="handleCollapse">
          <template #icon>
            <icon-material-symbols:left-panel-close-outline-rounded />
          </template>
        </NButton>
      </div>
    </div>

    <!-- Tabs -->
    <div
      class="mx-4 mb-2 flex rounded-lg bg-[rgb(var(--border-color)/0.15)] p-0.5 dark:bg-[#FFFFFF0A]"
      role="tablist"
      aria-label="对话筛选"
    >
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'active'"
        class="flex-1 cursor-pointer rounded-md px-3 py-1.5 text-center text-12px font-500 transition-all"
        :class="activeTab === 'active'
          ? 'bg-white text-[rgb(var(--primary-color))] shadow-sm dark:bg-[#FFFFFF14] dark:text-(--primary-color)'
          : 'text-#666 dark:text-#999'"
        @click="setActiveTab('active')"
      >
        活跃
      </button>
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'archived'"
        class="flex-1 cursor-pointer rounded-md px-3 py-1.5 text-center text-12px font-500 transition-all"
        :class="activeTab === 'archived'
          ? 'bg-white text-[rgb(var(--primary-color))] shadow-sm dark:bg-[#FFFFFF14] dark:text-(--primary-color)'
          : 'text-#666 dark:text-#999'"
        @click="setActiveTab('archived')"
      >
        已归档
      </button>
    </div>

    <div class="mx-4 mb-3 rounded-xl border border-#e8ebf0 bg-white/80 px-3 py-2.5 dark:border-#ffffff12 dark:bg-#ffffff05">
      <div class="mb-1.5 flex items-center justify-between gap-2">
        <span class="text-11px font-600 color-#7b8492">按时间查看</span>
        <span v-if="dateRange" class="text-10px color-#999">已筛选</span>
      </div>
      <NDatePicker v-model:value="dateRange" type="daterange" clearable size="small" class="w-full" />
    </div>

    <!-- List -->
    <div class="flex-1 overflow-y-auto px-2">
      <NSpin :show="sessionsLoading" class="h-full">
        <TransitionGroup name="session-list" tag="div">
          <div
            v-if="filteredSessions.length === 0 && !sessionsLoading"
            class="flex flex-col items-center justify-center gap-3 px-4 py-16 text-center"
          >
            <div class="flex h-11 w-11 items-center justify-center rounded-xl bg-[rgb(var(--primary-color)/0.08)]">
              <icon-material-symbols:chat-outline-rounded class="text-22px text-[rgb(var(--primary-color)/0.65)]" />
            </div>
            <span class="text-13px font-500 color-#8a93a1">{{ activeTab === 'active' ? '还没有活跃对话' : '还没有归档对话' }}</span>
            <span v-if="activeTab === 'active'" class="text-11px color-#adb3bd">点击上方按钮开始新的问答</span>
          </div>

          <div
            v-for="session in filteredSessions"
            :key="session.conversationId"
            class="group mx-1 mb-0.5 flex cursor-pointer items-center gap-2.5 rounded-lg px-3 py-2.5 transition-all"
            :class="session.conversationId === conversationId
              ? 'bg-[rgb(var(--primary-color)/0.08)]'
              : 'hover:bg-[rgb(var(--border-color)/0.3)] dark:hover:bg-[#FFFFFF08]'"
            @click="handleSelect(session.conversationId)"
          >
            <div class="shrink-0 flex h-7 w-7 items-center justify-center rounded-lg text-15px"
              :class="session.conversationId === conversationId
                ? 'bg-[rgb(var(--primary-color)/0.12)] text-[rgb(var(--primary-color))]'
                : 'bg-[rgb(var(--border-color)/0.2)] text-#999 dark:bg-[#FFFFFF0A]'"
            >
              <icon-material-symbols:chat-outline-rounded />
            </div>
            <div class="min-w-0 flex-1">
              <div
                class="truncate text-13px font-500"
                :class="session.conversationId === conversationId ? 'text-[rgb(var(--primary-color))]' : ''"
              >
                {{ session.title }}
              </div>
              <div class="text-11px color-#aaa">{{ formatDate(session.updatedAt) }}</div>
            </div>

            <!-- Action button -->
            <NPopconfirm v-if="activeTab === 'active'" @positive-click="handleArchive(session.conversationId)">
              <template #trigger>
                <NButton
                  class="shrink-0 transition-opacity"
                  :class="session.conversationId === conversationId ? '' : 'opacity-0 group-hover:opacity-100'"
                  text
                  size="tiny"
                  @click.stop
                >
                  <template #icon>
                    <icon-material-symbols:archive-outline-rounded class="text-15px color-#999 hover:color-#666" />
                  </template>
                </NButton>
              </template>
              归档后可在「已归档」中找回
            </NPopconfirm>
            <NButton
              v-else
              class="shrink-0 opacity-0 transition-opacity group-hover:opacity-100"
              text
              size="tiny"
              @click.stop="handleUnarchive(session.conversationId)"
            >
              <template #icon>
                <icon-material-symbols:unarchive-outline-rounded class="text-15px color-#999 hover:color-#666" />
              </template>
            </NButton>
          </div>
        </TransitionGroup>
      </NSpin>
    </div>
    </div>

  </div>
</template>

<style scoped>
.conversation-sidebar {
  z-index: 10;
}

.conversation-sidebar [role='tab']:focus-visible {
  outline: 2px solid rgb(var(--primary-color));
  outline-offset: 1px;
}

.session-list-enter-active,
.session-list-leave-active {
  transition: all 0.2s ease;
}
.session-list-enter-from,
.session-list-leave-to {
  opacity: 0;
  transform: translateX(-8px);
}

@media (max-width: 560px) {
  .conversation-sidebar {
    position: absolute;
    inset: 0 auto 0 0;
    width: min(86vw, 300px) !important;
    min-width: 0 !important;
    box-shadow: 10px 0 30px rgb(15 23 42 / 0.12);
  }

  .conversation-sidebar > div {
    width: min(86vw, 300px);
  }

  .conversation-sidebar--collapsed {
    transform: translateX(-100%);
    pointer-events: none;
    box-shadow: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .conversation-sidebar {
    transition: none !important;
  }

  .session-list-enter-active,
  .session-list-leave-active {
    transition: none !important;
  }
}
</style>

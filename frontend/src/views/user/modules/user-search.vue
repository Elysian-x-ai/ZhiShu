<script setup lang="ts">
import { enableStatusOptions } from '@/constants/common';

defineOptions({
  name: 'UserSearch'
});

const emit = defineEmits<{
  search: [];
}>();

const { formRef } = useNaiveForm();

const model = defineModel<Api.User.SearchParams>('model', { required: true });

watchEffect(() => {
  search();
});
async function search() {
  emit('search');
}
</script>

<template>
  <div class="toolbar-search min-w-0 flex flex-wrap items-center gap-8px">
    <NForm ref="formRef" :model="model" label-placement="left" :show-feedback="false" inline class="lt-sm:flex lt-sm:flex-col lt-sm:items-stretch">
      <NFormItem label="关键词" path="keyword">
        <NInput v-model:value="model.keyword" placeholder="请输入关键词" clearable class="lt-sm:w-full!" />
      </NFormItem>
      <NFormItem label="组织标签" path="userGender">
        <OrgTagCascader v-model:value="model.orgTag" clearable class="w-200px! lt-sm:w-full!" />
      </NFormItem>
      <NFormItem label="启用状态" path="status">
        <NSelect
          v-model:value="model.status"
          placeholder="请选择启用状态"
          :options="enableStatusOptions"
          clearable
          class="w-200px! lt-sm:w-full!"
        />
      </NFormItem>
    </NForm>
  </div>
</template>

<style scoped></style>

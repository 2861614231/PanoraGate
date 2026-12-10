<template>
  <component :is="type" v-bind="linkProps()">
    <slot />
  </component>
</template>

<script setup>
import { isExternal } from '@/utils/validate'

const props = defineProps({
  to: {
    type: [String, Object],
    required: true
  },
  newTab: Boolean
})
const router = useRouter()

const isExt = computed(() => {
  return isExternal(props.to)
})

const type = computed(() => {
  if (isExt.value || props.newTab) {
    return 'a'
  }
  return 'router-link'
})

function linkProps() {
  if (isExt.value || props.newTab) {
    return {
      href: isExt.value ? props.to : router.resolve(props.to).href,
      target: '_blank',
      rel: 'noopener'
    }
  }
  return {
    to: props.to
  }
}
</script>

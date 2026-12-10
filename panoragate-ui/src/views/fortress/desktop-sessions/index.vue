<template><div /></template>
<script setup name="DesktopSessions">
const router = useRouter(), route = useRoute()
onMounted(() => router.replace({ path: '/fortress/audit/sessions', query: { ...route.query, protocol: route.query.protocol || 'desktop' }, hash: route.hash }))
</script>

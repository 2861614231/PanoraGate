<template><div /></template>
<script setup name="FortressSessions">
const router = useRouter(), route = useRoute()
onMounted(() => router.replace({ path: '/fortress/audit/sessions', query: { ...route.query, protocol: route.query.protocol || 'ssh' }, hash: route.hash }))
</script>

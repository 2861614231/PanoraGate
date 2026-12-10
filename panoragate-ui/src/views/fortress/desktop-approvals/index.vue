<template><div /></template>
<script setup name="DesktopApprovals">
const router = useRouter(), route = useRoute()
onMounted(() => router.replace({ path: '/fortress/approvals/logins', query: { ...route.query, protocol: route.query.protocol || 'desktop' }, hash: route.hash }))
</script>

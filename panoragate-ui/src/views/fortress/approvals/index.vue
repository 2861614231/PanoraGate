<template><div /></template>
<script setup name="FortressApprovals">
const router = useRouter(), route = useRoute()
onMounted(() => router.replace({ path: '/fortress/approvals/logins', query: { ...route.query, protocol: route.query.protocol || 'ssh' }, hash: route.hash }))
</script>

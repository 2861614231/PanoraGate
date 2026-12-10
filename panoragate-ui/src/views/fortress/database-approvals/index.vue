<template><div /></template>
<script setup name="DatabaseApprovals">
const router = useRouter(), route = useRoute()
onMounted(() => router.replace({ path: '/fortress/approvals/logins', query: { ...route.query, protocol: route.query.protocol || 'database' }, hash: route.hash }))
</script>

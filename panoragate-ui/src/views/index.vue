<template>
  <div class="app-container pg-page pg-overview">
    <div class="pg-page-actions"><span class="pg-edition"><span />社区版</span></div>
    <section class="pg-welcome">
      <div class="pg-welcome-copy"><span class="pg-welcome-kicker">欢迎回来，{{ userStore.nickName || userStore.name }}</span><h2>让每一次运维<br />都有清晰的脉络。</h2><p>从资源接入、账号授权到安全连接与操作审计，在同一个工作台完成。</p><router-link v-if="allowed('/fortress/workbench/targets')" to="/fortress/workbench/targets"><el-button type="primary" size="large">进入我的资产<el-icon class="el-icon--right"><Right /></el-icon></el-button></router-link></div>
      <div class="pg-access-flow" aria-label="资源、身份、策略、审计运维流程"><div class="pg-flow-line" /><div v-for="item in flow" :key="item.title" class="pg-flow-step"><span class="pg-flow-icon"><el-icon><component :is="item.icon" /></el-icon></span><div><strong>{{ item.title }}</strong><span>{{ item.description }}</span></div><el-icon class="pg-flow-check"><Check /></el-icon></div></div>
    </section>
    <div class="pg-home-heading"><h2>快捷入口</h2><span>按工作流程组织你的运维工作</span></div>
    <div class="pg-module-grid">
      <router-link v-for="item in availableModules" :key="item.path" :to="item.path" class="pg-module-card"><span class="pg-module-icon" :style="{ '--module-color': item.color }"><el-icon><component :is="item.icon" /></el-icon></span><h3>{{ item.title }}<el-icon><TopRight /></el-icon></h3><p>{{ item.description }}</p><span class="pg-module-action">{{ item.action }}<el-icon><Right /></el-icon></span></router-link>
    </div>
    <el-empty v-if="!availableModules.length" description="暂无可用模块，请联系管理员分配菜单与资源权限" />
    <section class="pg-protocol-summary"><div><h3>一个入口，多种连接方式</h3><p>按授权访问主机、数据库与远程桌面。</p></div><div class="pg-protocol-badges"><ProtocolBadge v-for="protocol in ['ssh', 'mysql', 'postgresql', 'redis', 'rdp', 'vnc']" :key="protocol" :protocol="protocol" /></div></section>
  </div>
</template>
<script setup name="Index">
import useUserStore from '@/store/modules/user'
const userStore = useUserStore()
const router = useRouter()
const allowed = path => router.getRoutes().some(route => route.path === path)
const flow = [
  { title: '资源接入', description: '主机 · 数据库 · 远程桌面', icon: 'Monitor' },
  { title: '身份与策略', description: '托管账号 · 角色授权 · 访问控制', icon: 'Lock' },
  { title: '全程审计', description: '会话追踪 · 命令查询 · 录像回放', icon: 'DocumentChecked' }
]
const modules = [
  { title: '我的资产', path: '/fortress/workbench/targets', icon: 'Monitor', color: '#2463eb', description: '查看已授权入口，选择账号开始运维。', action: '连接资产' },
  { title: '资源管理', path: '/fortress/resources/assets', icon: 'Files', color: '#7960cf', description: '统一维护资产、IP 和多个协议入口。', action: '管理资产' },
  { title: '账号管理', path: '/fortress/credentials/accounts', icon: 'Key', color: '#1f9b89', description: '管理托管账号和登录凭据。', action: '管理账号' },
  { title: '审批中心', path: '/fortress/approvals/logins', icon: 'DocumentChecked', color: '#ca8b2f', description: '审核运维登录与敏感命令申请。', action: '处理审批' },
  { title: '运维审计', path: '/fortress/audit/sessions', icon: 'VideoCamera', color: '#4c7cad', description: '检索连接记录与命令，回放操作过程。', action: '查看审计' },
  { title: '规则管理', path: '/fortress/resources/rules', icon: 'SetUp', color: '#bf667e', description: '配置命令拦截、访问时段与审批规则。', action: '配置规则' }
]
const availableModules = computed(() => modules.filter(item => allowed(item.path)))
</script>
<style scoped>
.pg-edition { display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--pg-muted); border: 1px solid var(--pg-border); background: var(--pg-surface); padding: 8px 12px; border-radius: 5px; }
.pg-edition > span { width: 6px; height: 6px; border-radius: 50%; background: #159773; }
.pg-welcome { padding: 38px 42px; border: 1px solid var(--pg-border); background: linear-gradient(112deg, var(--pg-surface) 35%, var(--pg-accent-soft)); border-radius: 10px; display: grid; grid-template-columns: 1.4fr 1fr; gap: 60px; align-items: center; }
.pg-welcome-kicker { color: var(--pg-muted); font-size: 13px; }
.pg-welcome h2 { font-size: 31px; font-weight: 650; line-height: 1.5; letter-spacing: -1px; margin: 16px 0 14px; }
.pg-welcome p { font-size: 13px; color: var(--pg-muted); line-height: 1.9; max-width: 400px; margin-bottom: 24px; }
.pg-access-flow { position: relative; display: grid; gap: 14px; }
.pg-flow-step { position: relative; display: flex; align-items: center; gap: 14px; padding: 16px 18px; border: 1px solid var(--pg-border); background: var(--pg-surface); border-radius: 8px; box-shadow: var(--pg-shadow); }
.pg-flow-step:nth-of-type(3) { margin-left: 22px; }
.pg-flow-step:nth-of-type(4) { margin-left: 44px; }
.pg-flow-icon { display: grid; place-items: center; width: 38px; height: 38px; background: var(--pg-accent-soft); color: var(--el-color-primary); border-radius: 8px; font-size: 19px; flex-shrink: 0; }
.pg-flow-step strong { display: block; font-size: 13px; font-weight: 600; margin-bottom: 6px; }
.pg-flow-step div > span { display: block; font-size: 11px; color: var(--pg-muted); }
.pg-flow-check { margin-left: auto; color: #159773; }
.pg-home-heading { display: flex; justify-content: space-between; align-items: center; margin: 28px 0 16px; }
.pg-home-heading h2 { margin: 0; font-size: 16px; font-weight: 600; }
.pg-home-heading span { color: var(--pg-muted); font-size: 12px; }
.pg-module-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 18px; }
.pg-module-card { padding: 24px; border: 1px solid var(--pg-border); background: var(--pg-surface); border-radius: 9px; transition: border-color .15s; }
.pg-module-card:hover { border-color: var(--el-color-primary-light-5); }
.pg-module-icon { display: grid; place-items: center; width: 39px; height: 39px; font-size: 20px; background: color-mix(in srgb, var(--module-color) 10%, var(--pg-surface)); color: var(--module-color); border-radius: 8px; }
.pg-module-card h3 { display: flex; justify-content: space-between; align-items: center; font-size: 15px; font-weight: 600; margin: 20px 0 10px; }
.pg-module-card h3 > .el-icon { color: var(--pg-muted); font-size: 13px; }
.pg-module-card p { font-size: 12px; color: var(--pg-muted); line-height: 1.8; margin-bottom: 22px; }
.pg-module-action { display: flex; align-items: center; gap: 8px; color: var(--el-color-primary); font-size: 12px; }
.pg-protocol-summary { margin-top: 22px; display: flex; align-items: center; justify-content: space-between; gap: 20px; padding: 23px 25px; border: 1px solid var(--pg-border); border-radius: 9px; background: var(--pg-surface); }
.pg-protocol-summary h3 { font-size: 14px; font-weight: 600; margin: 0 0 9px; }
.pg-protocol-summary p { font-size: 12px; color: var(--pg-muted); margin: 0; }
.pg-protocol-badges { display: flex; gap: 9px; flex-wrap: wrap; }
@media (max-width: 1200px) { .pg-welcome { gap: 25px; padding: 28px; } .pg-module-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } .pg-protocol-summary { flex-wrap: wrap; } }
@media (max-width: 767px) { .pg-welcome { grid-template-columns: minmax(0, 1fr); padding: 24px; } .pg-welcome h2 { font-size: 27px; } .pg-access-flow { display: none; } .pg-module-grid { grid-template-columns: minmax(0, 1fr); } .pg-home-heading span { display: none; } }
</style>

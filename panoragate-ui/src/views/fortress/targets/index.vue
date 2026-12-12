<template>
  <div :class="terminalWorkspace || assetConnection ? 'pg-shell-workspace' : 'app-container pg-page'">
    <HostTerminalWorkspace v-if="terminalWorkspace" :hosts="rows" :host-groups="hostGroups" :loading="loading" :sessions="terminalSessions" :connection-dialog-id="terminalDialogId"
      v-model:active-session="activeTerminalSession" @select-host="showAccounts" @refresh="load" @close-session="closeTerminalSession">
      <template #terminal="{ session, preferences, active, register, onShortcut }">
        <AssetConnectionConsole :files="session.files" @open-files="openDesktopFiles(session)" @close-files="session.files = null"
          @files-sent="clearConnectionCredentials(session.files)" :register="register" :connection="session.connection" :address="session.address" :preferences="preferences" :active="active"
          @credentials-sent="clearConnectionCredentials(session.connection)" @shortcut="onShortcut" />
      </template>
    </HostTerminalWorkspace>
    <section v-else-if="assetConnection" class="pg-direct-connection" aria-label="资产连接" v-loading="loading || startingDirectConnection">
      <AssetConnectionConsole v-if="directSession" :files="directSession.files" @open-files="openDesktopFiles(directSession)"
        @close-files="directSession.files = null" @files-sent="clearConnectionCredentials(directSession.files)" :connection="directSession.connection"
        :address="directSession.address" :preferences="directPreferences" active label-actions
        @credentials-sent="clearConnectionCredentials(directSession.connection)" />
      <el-result v-else-if="!loading && !startingDirectConnection" class="pg-direct-empty" icon="warning" :title="directError">
        <template #extra><router-link to="/fortress/workbench/targets"><el-button>返回我的资产</el-button></router-link></template>
      </el-result>
    </section>
    <div v-else class="pg-page-body pg-host-layout">
      <aside class="pg-host-sidebar" aria-labelledby="target-groups-title">
        <header class="pg-host-sidebar-header"><h2 id="target-groups-title">主机分组</h2></header>
        <div class="pg-host-group-tree" v-loading="loading">
          <el-tree :data="groupTree" node-key="id" :props="{ label: 'groupName' }" :indent="16"
            highlight-current :current-node-key="selectedGroup" :expand-on-click-node="false" default-expand-all
            aria-label="授权主机分组" @node-click="item => selectedGroup = item.id">
            <template #default="{ node, data }">
              <span class="target-group-node">
                <el-icon class="target-group-icon" aria-hidden="true"><FolderOpened v-if="!node.isLeaf && node.expanded" /><Folder v-else /></el-icon>
                <span class="target-group-name" :title="data.groupName">{{ data.groupName }}</span>
              </span>
            </template>
          </el-tree>
        </div>
      </aside>
      <section class="pg-target-content" aria-labelledby="target-results-title">
        <div class="pg-list-toolbar pg-target-filter">
          <div class="pg-list-filters pg-target-filters">
            <el-input v-model="keyword" clearable prefix-icon="Search" aria-label="搜索授权资产" placeholder="搜索资产、IP 或入口名称" />
            <el-radio-group v-model="selectedCategory" class="pg-target-categories" aria-label="资产分类">
              <el-radio-button v-for="category in categories" :key="category.value" :value="category.value">
                {{ category.label }} ({{ category.count }})
              </el-radio-button>
            </el-radio-group>
          </div>
          <div class="pg-target-actions">
            <el-button tag="a" icon="Monitor" :href="workspaceHref" target="_blank" rel="noopener">运维终端</el-button>
            <el-button icon="Refresh" :loading="loading" @click="load">刷新授权</el-button>
            <el-radio-group v-model="viewMode" aria-label="资产显示方式">
              <el-radio-button value="list"><el-icon><List /></el-icon><span>列表</span></el-radio-button>
              <el-radio-button value="cards"><el-icon><Grid /></el-icon><span>卡片</span></el-radio-button>
            </el-radio-group>
          </div>
        </div>
        <div class="pg-target-results" v-loading="loading">
          <div class="pg-section-title"><h2 id="target-results-title">{{ categories.find(item => item.value === selectedCategory)?.label }}</h2><span>共 {{ filtered.length }} 个连接入口</span></div>
          <ListTable v-if="viewMode === 'list'" :data="pageRows" :row-key="row => row.fortressEndpointId + ':' + row.fortressAssetIpId" :empty-text="emptyAssetText">
            <el-table-column label="资产名称" min-width="200"><template #default="{ row }"><div class="pg-identity"><span class="pg-identity-icon"><el-icon><Monitor /></el-icon></span><div><strong :title="row.assetName">{{ row.assetName }}</strong><span class="pg-secondary">{{ row.componentName }}</span></div></div></template></el-table-column>
            <el-table-column label="连接地址" min-width="180"><template #default="{ row }"><span class="pg-mono">{{ row.ipAddress }}:{{ row.port }}</span></template></el-table-column>
            <el-table-column label="协议" width="135"><template #default="{ row }"><ProtocolBadge :protocol="row.protocol" /></template></el-table-column>
            <el-table-column label="操作" width="130" fixed="right"><template #default="{ row }"><el-button link type="primary" icon="Connection" @click="showAccounts(row)">连接资产</el-button></template></el-table-column>
          </ListTable>
          <ListViewport v-else>
            <div v-if="filtered.length" class="pg-target-grid">
              <article v-for="row in pageRows" :key="row.fortressEndpointId + ':' + row.fortressAssetIpId" class="pg-target-card">
                <div class="pg-card-top"><span class="pg-identity-icon"><el-icon><Monitor /></el-icon></span><ProtocolBadge :protocol="row.protocol" /></div>
                <h3>{{ row.assetName }}</h3><p>{{ row.componentName }}</p><div class="pg-mono">{{ row.ipAddress }}:{{ row.port }}</div>
                <el-button type="primary" plain icon="Connection" @click="showAccounts(row)">{{ row.loginApprovalRequired ? '连接资产' : '选择账号并连接' }}</el-button>
              </article>
            </div>
            <el-empty v-else :description="emptyAssetText" />
          </ListViewport>
          <ListPagination v-model:page="page" v-model:page-size="pageSize" :total="total" />
        </div>
      </section>
    </div>
    <Teleport v-if="!assetConnection || fileParent" :to="dialogContainer || 'body'" :disabled="!terminalWorkspace" defer>
    <el-dialog v-model="dialog" title="连接资产" :width="approvalRequired ? 'min(800px, 96vw)' : 'min(640px, 96vw)'" destroy-on-close @close="closeAccounts">
      <div v-if="target" class="pg-connection-target">
        <strong>{{ target.assetName }}</strong>
        <span class="pg-mono pg-secondary">{{ target.ipAddress }}:{{ target.port }}</span>
        <ProtocolBadge :protocol="target.protocol" />
      </div>
      <el-alert v-if="fileParent" type="info" :closable="false" title="通过同一主机的 SSH 入口打开 SFTP。请使用已授权的 SSH 账号，桌面密码不会复用。" />
      <el-form v-if="connectionProtocols.length > 1 || protocolTargets.length > 1" class="pg-entry-form" label-width="76px">
        <el-form-item v-if="connectionProtocols.length > 1" label="协议">
          <el-radio-group class="pg-connection-options" :model-value="target.protocol" aria-label="协议" @change="changeConnectionProtocol">
            <el-radio-button v-for="option in connectionProtocols" :key="option" :value="option">{{ option.toUpperCase() }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="protocolTargets.length > 1" label="连接入口">
          <el-select :model-value="targetKey(target)" :append-to="dialogContainer" aria-label="连接入口" @change="changeConnectionTarget">
            <el-option v-for="entry in protocolTargets" :key="targetKey(entry)" :value="targetKey(entry)"
              :label="`${entry.ipAddress}:${entry.port} · ${entry.componentName}`" />
          </el-select>
        </el-form-item>
      </el-form>
      <p v-if="openingAccounts" class="pg-connection-loading" role="status">正在读取连接权限…</p>
      <el-result v-else-if="accountsError" icon="warning" title="无法读取连接权限">
        <template #extra><el-button @click="showAccounts(target, fileParent)">重试</el-button></template>
      </el-result>
      <div v-else class="pg-connection-main" :class="{ 'has-approval': approvalRequired }">
        <section v-if="approvalRequired" class="pg-pass-panel" aria-label="可用登录凭证">
          <div class="pg-connection-section-heading">
            <h3>可用登录凭证 <span class="pg-pass-count">{{ availablePasses.length }}</span></h3>
            <el-button class="pg-pass-refresh" text circle icon="Refresh" aria-label="刷新登录凭证" title="刷新登录凭证" :loading="refreshingPasses" @click="loadApprovals().catch(() => {})" />
          </div>
          <div v-if="availablePasses.length" class="pg-pass-list" role="group" aria-label="选择登录凭证">
            <label v-for="pass in availablePasses" :key="pass.id" class="pg-pass-card" :class="{ 'is-selected': selectedPassId === pass.id }">
              <input type="radio" name="connection-pass" :checked="selectedPassId === pass.id" @change="chooseApproval(pass)" />
              <span class="pg-pass-details">
                <span class="pg-pass-name"><strong>{{ pass.accountName }}</strong><span class="pg-pass-mode">{{ pass.usageMode === 'window' ? '时段内多次' : '单次' }}</span></span>
                <span class="pg-pass-period" :title="authorizationPeriod(pass)">{{ connectionPassPeriod(pass) }}</span>
              </span>
            </label>
          </div>
          <div v-else class="pg-connection-empty" role="status">
            <strong>暂无可用授权</strong>
            <span>已通过且当前有效的授权会显示在这里。</span>
          </div>
        </section>
        <section class="pg-connection-login" aria-label="连接设置">
          <h3 v-if="approvalRequired">连接设置</h3>
          <p v-if="selectedApproval" class="pg-pass-deadline">可连接至 {{ approvalTime(selectedApproval.windowEnd || selectedApproval.expiresAt) }}</p>
          <el-form v-if="loginOptions.length && (approvalRequired === false || selectedApproval)" label-width="76px"
            @submit.prevent="approvalRequired ? connectApproved() : connectSelected()">
            <el-form-item v-if="loginOptions.length > 1 && (!approvalRequired || selectedApproval?.accountId === '*')" label="登录方式">
              <el-radio-group class="pg-connection-options" :model-value="selectedLogin" aria-label="登录方式" @change="selectLogin">
                <el-radio-button v-for="option in loginOptions" :key="option.id" :value="option.id">{{ option.label }}</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item v-if="selectedLogin && (!manualMode || needsUsername)" :label="manualMode ? '账号' : '授权账号'" :required="manualMode && !fixedApprovalAccount">
              <el-input v-if="manualMode && !fixedApprovalAccount" :model-value="username" maxlength="128" autocomplete="off" placeholder="请输入账号" @update:model-value="updateUsername" />
              <span v-else class="pg-connection-account">{{ username }}</span>
            </el-form-item>
            <el-form-item v-if="passwordEditable" :label="target.protocol === 'vnc' ? 'VNC 密码' : '密码'" required>
              <el-input v-model="password" type="password" maxlength="8192" autocomplete="new-password" :placeholder="target.protocol === 'vnc' ? '请输入 VNC 服务密码' : '请输入密码'" />
              <span v-if="needsAccountPassword" class="pg-credential-note">该授权账号未保存{{ target.protocol === 'vnc' ? ' VNC ' : '' }}密码，仅需输入本次连接的密码。</span>
            </el-form-item>
            <p v-else-if="selectedLogin" class="pg-credential-summary">将使用服务端保存的托管{{ target.protocol === 'vnc' ? ' VNC ' : '' }}密码，无需手动输入。</p>
            <el-form-item v-if="needsDatabase" label="数据库" required>
              <el-input v-model="database" maxlength="128" autocomplete="off" />
            </el-form-item>
            <el-form-item v-if="!fileParent && target.protocol === 'ssh'" label="连接模式">
              <el-radio-group v-model="filesOnly" size="small" aria-label="连接模式">
                <el-radio-button :value="false">SSH 终端</el-radio-button>
                <el-radio-button :value="true">SFTP 文件管理</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item class="pg-connect-action">
              <el-button type="primary" native-type="submit" :disabled="!canConnect || (approvalRequired && !matchesSelectedApproval)">{{ approvalRequired ? '登录' : '网页登录' }}</el-button>
            </el-form-item>
          </el-form>
          <div v-else class="pg-connection-empty" role="status">
            <strong>{{ !loginOptions.length ? '无可用登录方式' : availablePasses.length ? '请选择登录凭证' : '此资产需要登录审批' }}</strong>
            <span>{{ !loginOptions.length ? '此入口未授权托管账号或手动登录。' : availablePasses.length ? '选中登录凭证后，可在此确认连接账号。' : '请先申请授权，审批通过且进入使用时段后即可连接。' }}</span>
          </div>
        </section>
      </div>
      <template v-if="approvalRequired && !openingAccounts && !accountsError" #footer>
        <div class="pg-connection-footer">
          <el-button link type="primary" @click="viewApprovalHistory">查看申请记录</el-button>
          <el-button :type="availablePasses.length ? 'default' : 'primary'" :disabled="!loginOptions.length" @click="openApply">申请授权</el-button>
        </div>
      </template>
    </el-dialog>
    <el-dialog v-model="applyVisible" title="申请授权" width="min(680px, 96vw)" :append-to-body="!terminalWorkspace">
      <p>{{ selected }}</p>
      <el-form label-width="100px" @submit.prevent="apply">
        <el-form-item label="申请账号">
          <el-select v-model="applyAccount" :append-to="dialogContainer" style="width: 100%">
            <el-option label="不指定账号" value="*" />
            <el-option v-for="option in loginOptions" :key="option.id" :label="option.label" :value="option.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="applyAccount === 'manual' && needsUsername" label="手动登录账号"><el-input v-model="applyUsername" maxlength="128" /></el-form-item>
        <el-form-item label="使用方式">
          <el-radio-group v-model="approvalUsageMode">
            <el-radio-button value="once">单次审批</el-radio-button>
            <el-radio-button value="window">时间段审批</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="快捷选择">
          <div class="pg-approval-presets" role="group" aria-label="快捷选择授权时长">
            <el-button v-for="hours in approvalHourOptions" :key="hours" size="small" native-type="button"
              :type="selectedApprovalHours === hours ? 'primary' : ''" :aria-pressed="selectedApprovalHours === hours"
              @click="selectApprovalHours(hours)">{{ hours }}小时</el-button>
          </div>
        </el-form-item>
        <el-form-item label="使用时间段" required>
          <el-date-picker :model-value="approvalWindow" :append-to="dialogContainer" type="datetimerange" range-separator="至" start-placeholder="开始时间" end-placeholder="结束时间"
            @update:model-value="editApprovalWindow" />
        </el-form-item>
        <el-form-item label="运维原因"><el-input v-model="applyReason" type="textarea" placeholder="选填" maxlength="500" show-word-limit /></el-form-item>
        <el-form-item><el-button type="primary" native-type="submit" :loading="applying">提交申请</el-button></el-form-item>
      </el-form>
    </el-dialog>
    </Teleport>
  </div>
</template>
<script setup name="FortressTargets">
import { useId } from 'vue'
import { useClientPagination } from '../usePagination'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import ListViewport from '../components/ListViewport.vue'
import { myTargets, myAccounts, loginApprovalRequired } from '@/api/fortress'
import { myTargetConnectionPasses } from '@/api/fortress/lists'
import * as sshApi from '@/api/fortress/ssh'
import { ElMessage } from 'element-plus'
import * as desktopApi from '@/api/fortress/desktop'
import AssetConnectionConsole from '../components/AssetConnectionConsole.vue'
import HostTerminalWorkspace from '../components/HostTerminalWorkspace.vue'
import * as databaseApi from '@/api/fortress/database'
import { ALL_HOSTS, descendants } from '../assets/hostGroups.js'
import { connectionGroups, groupKey, defaults as terminalDefaults } from '../components/hostTerminalState.js'
import { HOST_TERMINAL_ROUTE } from '@/utils/menuNavigation.mjs'
import { openConnectionWindow, receiveConnection } from './connectionWindow.js'
import { connectionFamily } from './connectionProtocol.js'
import { protocolChoices, targetForProtocol, useConnectionCredentials } from './connectionForm.js'
import { approvalWindowForHours, connectionPassPeriod, nextConnectionPass, usableConnectionPasses } from './connectionPasses.js'
import { approvalTime, authorizationPeriod } from '../login-approvals/approvalState.js'
import { approvalHistoryLocation } from '../login-approvals/approvalHistory.js'
const props = defineProps({ terminalWorkspace: Boolean, assetConnection: Boolean })
const router = useRouter(), route = useRoute()
const filesOnly = ref(false), fileParent = shallowRef(null)
const terminalDialogId = `pg-terminal-dialogs-${useId()}`
const dialogContainer = computed(() => props.terminalWorkspace ? `#${terminalDialogId}` : undefined)
const terminalSessions = ref([]), activeTerminalSession = ref('new')
const directSession = ref(), directError = ref(''), startingDirectConnection = ref(props.assetConnection)
const directPreferences = structuredClone(terminalDefaults)
const approvalApis = { ssh: sshApi, database: databaseApi, desktop: desktopApi }
const unsupportedProtocol = '此协议不支持网页连接'
let nextTerminalSession = 0
let accountRequest = 0
let approvalRefreshRequest = 0
const rows = ref([]), loading = ref(false), keyword = ref(''), dialog = ref(false), accounts = ref([])
const workspaceHref = computed(() => router.hasRoute(HOST_TERMINAL_ROUTE) ? router.resolve({ name: HOST_TERMINAL_ROUTE }).href : undefined)
const isRequestedTarget = row => row.fortressEndpointId === route.query.endpointId && row.fortressAssetIpId === route.query.ipId
const hostGroups = ref([])
const target = ref(), targetPasses = ref([]), approvalRequired = ref(null)
const applyVisible = ref(false), applying = ref(false), applyReason = ref(''), applyUsername = ref(''), applyAccount = ref('*')
const approvalUsageMode = ref('once'), approvalWindow = ref([]), selectedPassId = ref(null)
const approvalHourOptions = [2, 4, 8, 24, 48]
const selectedApprovalHours = ref(null)
const selected = computed(() => target.value ? `${target.value.assetName} · ${target.value.ipAddress}:${target.value.port}` : '')
const openingAccounts = ref(false), accountsError = ref(false), refreshingPasses = ref(false)
const targetKey = row => `${row.fortressEndpointId}:${row.fortressAssetIpId}`
const connectionTargets = computed(() => fileParent.value ? desktopFileTargets(fileParent.value) : props.assetConnection || !target.value?.fortressAssetId
  ? [] : rows.value.filter(row => row.fortressAssetId === target.value.fortressAssetId))
const connectionProtocols = computed(() => protocolChoices(connectionTargets.value))
const protocolTargets = computed(() => connectionTargets.value.filter(entry => entry.protocol === target.value?.protocol))
const { selectedLogin, loginOptions, username, password, database, manualMode, needsUsername, needsDatabase,
  passwordEditable, needsAccountPassword, approvalIdentity, canConnect, selectLogin, selectDefaultLogin, updateUsername, selectApproval,
  connectionIdentity, reset: resetLogin } = useConnectionCredentials(target, accounts)
const availablePasses = computed(() => usableConnectionPasses(targetPasses.value, loginOptions.value))
const selectedApproval = computed(() => availablePasses.value.find(pass => pass.id === selectedPassId.value))
const fixedApprovalAccount = computed(() => !!selectedApproval.value && selectedApproval.value.accountId !== '*')
const matchesSelectedApproval = computed(() => selectedApproval.value?.accountId === '*' ||
  (selectedApproval.value?.accountId === 'manual' ? manualMode.value && (!needsUsername.value || approvalIdentity.value?.manualUsername === selectedApproval.value.accountName)
    : selectedApproval.value?.accountId === approvalIdentity.value?.accountId))
const selectedGroup = ref(ALL_HOSTS), selectedCategory = ref(''), viewMode = ref('cards')
const groupTree = computed(() => [{ id: ALL_HOSTS, groupName: '全部主机',
  children: connectionGroups(hostGroups.value, rows.value) }])
const groupedTargets = computed(() => {
  if (selectedGroup.value === ALL_HOSTS) return rows.value
  const ids = descendants(hostGroups.value, selectedGroup.value)
  return rows.value.filter(row => ids.has(groupKey(row)))
})
watch(groupedTargets, items => {
  if (!items.length && selectedGroup.value !== ALL_HOSTS) selectedGroup.value = ALL_HOSTS
})
const categoryDefinitions = [
  { value: '', label: '全部资产' },
  { value: 'ssh', label: 'SSH 主机' },
  { value: 'database', label: '数据库' },
  { value: 'desktop', label: '远程桌面' }
]
function matchesCategory(row, value) { return !value || connectionFamily(row.protocol) === value }
const categories = computed(() => categoryDefinitions.map(item => ({
  ...item, count: groupedTargets.value.filter(row => matchesCategory(row, item.value)).length
})))
const searchTerm = computed(() => keyword.value.trim().toLowerCase())
const filtered = computed(() => groupedTargets.value.filter(row => matchesCategory(row, selectedCategory.value) &&
  [row.assetName, row.ipAddress, row.protocol, row.componentName].some(value => String(value ?? '').toLowerCase().includes(searchTerm.value))))
const emptyAssetText = computed(() => searchTerm.value || selectedCategory.value || selectedGroup.value !== ALL_HOSTS
  ? '没有匹配的资产，请调整筛选条件' : '暂无授权资产，请联系管理员分配资源授权')
async function load() {
  loading.value = true
  try {
    const response = await myTargets()
    rows.value = response.data || []
    hostGroups.value = response.hostGroups || []
  } finally { loading.value = false }
}
async function loadDirectEntry(launchHash) {
  try {
    if (!launchHash) { directError.value = '连接信息已失效，请返回我的资产重新连接'; return }
    const [launch] = await Promise.all([receiveConnection(launchHash), load()])
    const row = rows.value.find(isRequestedTarget)
    if (!row) { directError.value = '找不到有权连接的资产入口'; return }
    const payload = launch?.payload
    if (!payload || payload.endpointId !== row.fortressEndpointId || payload.ipId !== row.fortressAssetIpId || payload.protocol !== row.protocol) {
      directError.value = '连接信息已失效，请返回我的资产重新连接'
      return
    }
    if (!connectionFamily(payload.protocol)) {
      directError.value = unsupportedProtocol
      return
    }
    directSession.value = { address: `${row.ipAddress}:${row.port}`, connection: payload }
  } catch { directError.value = '无法读取授权资产' }
  finally { startingDirectConnection.value = false }
}
function changeConnectionTarget(key) {
  const row = protocolTargets.value.find(entry => targetKey(entry) === key)
  if (row) void showAccounts(row, fileParent.value)
}
function changeConnectionProtocol(protocol) {
  const row = targetForProtocol(connectionTargets.value, protocol, target.value.fortressAssetIpId)
  if (row) void showAccounts(row)
}
function desktopFileTargets(session) {
  const { endpointId, ipId } = session.connection
  const host = rows.value.find(r => r.fortressEndpointId === endpointId && r.fortressAssetIpId === ipId)
  return !host?.fortressAssetId ? [] : rows.value.filter(r => r.protocol === 'ssh' && r.fortressAssetId === host.fortressAssetId && r.fortressAssetIpId === ipId)
}
function openDesktopFiles(session) {
  const endpoint = desktopFileTargets(session)[0]
  if (!endpoint) {
    ElMessage.warning(session.connection.protocol === 'rdp'
      ? '当前未启用 RDP 交换盘，请在角色资源授权中开启交换盘，并确认目标允许驱动器重定向。'
      : '此主机 IP 没有可用的 SSH 入口，请先配置并授权 SSH 账号与 SFTP 文件权限。')
    return
  }
  void showAccounts(endpoint, session)
}
async function showAccounts(row, parent = null) {
  if (!connectionFamily(row.protocol)) { ElMessage.warning(unsupportedProtocol); return }
  const request = ++accountRequest
  resetLogin()
  fileParent.value = parent?.connection ? parent : null
  filesOnly.value = !!fileParent.value
  target.value = row
  directError.value = ''
  accounts.value = []; targetPasses.value = []; approvalRequired.value = null; selectedPassId.value = null
  applyVisible.value = false; accountsError.value = false; refreshingPasses.value = false
  openingAccounts.value = true; dialog.value = true
  try {
    const [accountResponse, requiredResponse] = await Promise.all([
      myAccounts(row.fortressEndpointId, row.fortressAssetIpId), loginApprovalRequired(row.fortressEndpointId, row.fortressAssetIpId)
    ])
    if (request !== accountRequest) return
    if (typeof requiredResponse.data !== 'boolean') throw new Error('Missing approval policy')
    const approvalResponse = requiredResponse.data ? await myTargetConnectionPasses(row.fortressEndpointId, row.fortressAssetIpId) : null
    if (request !== accountRequest) return
    accounts.value = accountResponse.data || []
    approvalRequired.value = requiredResponse.data
    if (approvalRequired.value) updatePasses(approvalResponse?.data?.items || [])
    else selectDefaultLogin()
  } catch { if (request === accountRequest) accountsError.value = true }
  finally { if (request === accountRequest) openingAccounts.value = false }
}
function closeAccounts() { fileParent.value = null; ++accountRequest; openingAccounts.value = false; refreshingPasses.value = false; applyVisible.value = false; selectedPassId.value = null; resetLogin() }
async function loadApprovals() {
  if (approvalRequired.value !== true) return
  const request = accountRequest, refresh = ++approvalRefreshRequest
  const row = target.value
  refreshingPasses.value = true
  try {
    const response = await myTargetConnectionPasses(row.fortressEndpointId, row.fortressAssetIpId)
    if (request === accountRequest && refresh === approvalRefreshRequest) updatePasses(response.data.items || [])
  } finally {
    if (request === accountRequest && refresh === approvalRefreshRequest) refreshingPasses.value = false
  }
}
function openConnection(payload) {
  if (fileParent.value) {
    if (!payload.filesOnly || !desktopFileTargets(fileParent.value).some(r => r.fortressEndpointId === payload.endpointId && r.fortressAssetIpId === payload.ipId)) return
    fileParent.value.files = payload
    dialog.value = false
    resetLogin()
    return
  }
  if (!connectionFamily(payload.protocol)) { ElMessage.warning(unsupportedProtocol); return }
  if (!props.terminalWorkspace) {
    const opened = openConnectionWindow(hash => router.resolve({ name: 'FortressAssetConnection',
      query: { endpointId: payload.endpointId, ipId: payload.ipId }, hash }).href, { payload })
    if (!opened) { ElMessage.warning('无法打开连接标签页，请允许此站点打开新标签页后重试'); return }
    dialog.value = false
    resetLogin()
    return
  }
  dialog.value = false
  resetLogin()
  const { ipAddress, port } = target.value
  const session = { id: `session-${++nextTerminalSession}`, ipAddress, address: `${ipAddress}:${port}`, connection: payload }
  terminalSessions.value.push(session)
  activeTerminalSession.value = session.id
}
function closeTerminalSession(id) {
  const index = terminalSessions.value.findIndex(session => session.id === id)
  if (index < 0) return
  terminalSessions.value.splice(index, 1)
  if (activeTerminalSession.value === id) activeTerminalSession.value = (terminalSessions.value[index] || terminalSessions.value[index - 1])?.id || 'new'
}
function connect(identity) {
  openConnection({ endpointId: target.value.fortressEndpointId, ipId: target.value.fortressAssetIpId,
    protocol: target.value.protocol, ...(target.value.protocol === 'ssh' && filesOnly.value ? { filesOnly: true } : {}), ...identity })
}
function connectSelected() {
  if (approvalRequired.value !== false) return
  const identity = connectionIdentity()
  if (identity) connect(identity)
}
function connectApproved() {
  const approval = selectedApproval.value
  if (approvalRequired.value !== true || !approval || !matchesSelectedApproval.value) return
  const identity = connectionIdentity()
  if (identity) connect({ ...identity, approvalId: approval.id })
}
function clearConnectionCredentials(payload) {
  delete payload.manualLogin
  delete payload.accountPassword
}
function chooseApproval(row) {
  if (row.id === selectedPassId.value) return
  if (row.accountId === '*') { resetLogin(); selectDefaultLogin() }
  else selectApproval(row)
  selectedPassId.value = row.id
}
function updatePasses(items) {
  targetPasses.value = items
  const next = nextConnectionPass(availablePasses.value, selectedPassId.value)
  if (next) chooseApproval(next)
  else if (selectedPassId.value !== null) { selectedPassId.value = null; resetLogin() }
}
function viewApprovalHistory() {
  if (!target.value) return
  const location = approvalHistoryLocation(target.value)
  dialog.value = false
  void router.push(location)
}
function openApply() {
  applyAccount.value = '*'; applyUsername.value = ''; applyReason.value = ''; approvalUsageMode.value = 'once'
  selectApprovalHours(2)
  applyVisible.value = true
}
function selectApprovalHours(hours) {
  approvalWindow.value = approvalWindowForHours(hours)
  selectedApprovalHours.value = hours
}
function editApprovalWindow(range) {
  approvalWindow.value = range
  selectedApprovalHours.value = null
}
async function apply() {
  const row = target.value, request = accountRequest
  if (applying.value || approvalRequired.value !== true) return
  const reason = applyReason.value.trim()
  if (reason.length > 500) { ElMessage.warning('运维原因不能超过 500 字'); return }
  const username = applyUsername.value.trim()
  if (applyAccount.value === 'manual' && needsUsername.value && !username) { ElMessage.warning('请输入手动登录账号'); return }
  const identity = applyAccount.value === '*' ? {} : applyAccount.value === 'manual' ? { manualUsername: username } : { accountId: applyAccount.value }
  const [windowStart, windowEnd] = approvalWindow.value || []
  if (!windowStart || !windowEnd || new Date(windowEnd) <= new Date(windowStart)) { ElMessage.warning('请选择有效的授权时间段'); return }
  applying.value = true
  try {
    await approvalApis[connectionFamily(row.protocol)].requestApproval({ endpointId: row.fortressEndpointId, ipId: row.fortressAssetIpId,
      ...identity, reason, usageMode: approvalUsageMode.value, windowStart: new Date(windowStart).toISOString(), windowEnd: new Date(windowEnd).toISOString() })
    ElMessage.success('申请已提交，可在「查看申请记录」跟踪进度')
    if (request === accountRequest) { applyVisible.value = false; await loadApprovals().catch(() => {}) }
  } finally { applying.value = false }
}
onMounted(async () => {
  if (props.assetConnection) { await loadDirectEntry(route.hash.startsWith('#connect-') ? route.hash : undefined); return }
  await load()
  const requestedTarget = props.terminalWorkspace && rows.value.find(isRequestedTarget)
  if (requestedTarget) await showAccounts(requestedTarget)
})
let approvalRefresh
function startApprovalRefresh() {
  if (approvalRefresh) return
  approvalRefresh = setInterval(() => {
    if (!document.hidden && dialog.value && approvalRequired.value === true && !openingAccounts.value && !applying.value && !refreshingPasses.value)
      void loadApprovals().catch(() => {})
  }, 10000)
}
function stopApprovalRefresh() { clearInterval(approvalRefresh); approvalRefresh = undefined }
onMounted(startApprovalRefresh)
onActivated(startApprovalRefresh)
onDeactivated(stopApprovalRefresh)
onBeforeUnmount(stopApprovalRefresh)
const { page, pageSize, total, pageRows } = useClientPagination(filtered, [selectedGroup, selectedCategory, keyword])
</script>
<style scoped>
.pg-approval-presets { display: flex; flex-wrap: wrap; gap: 6px; }
.pg-approval-presets .el-button + .el-button { margin-left: 0; }
.pg-connection-options { max-width: 100%; flex-wrap: nowrap; overflow-x: auto; padding-right: 1px; }
.pg-connection-options :deep(.el-radio-button) { flex: none; }
.pg-connection-target { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px; margin-bottom: 16px; overflow-wrap: anywhere; }
.pg-connection-target strong { color: var(--pg-text); font-size: 15px; }
.pg-entry-form { margin-bottom: 14px; }
.pg-entry-form :deep(.el-form-item) { margin-bottom: 10px; }
.pg-entry-form :deep(.el-form-item:last-child) { margin-bottom: 0; }
.pg-connection-loading { color: var(--pg-muted); padding: 12px 0; }
.pg-connection-main.has-approval { display: grid; grid-template-columns: minmax(0, 5fr) minmax(0, 7fr); gap: 24px; }
.pg-pass-panel, .pg-connection-login { min-width: 0; }
.has-approval .pg-connection-login { padding-left: 24px; border-left: 1px solid var(--pg-border); }
.pg-connection-section-heading { display: flex; gap: 8px; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.pg-connection-main h3 { margin: 0; font-size: 14px; font-weight: 600; line-height: 26px; color: var(--pg-text); }
.pg-pass-count { margin-left: 5px; padding: 1px 6px; border-radius: 9px; background: var(--pg-subtle); color: var(--pg-muted); font-size: 11px; font-weight: 500; }
.pg-pass-refresh { width: 26px; height: 26px; padding: 0; color: var(--pg-muted); }
.pg-pass-list { display: grid; gap: 6px; padding: 2px; max-height: min(300px, 42vh); overflow-y: auto; scrollbar-width: thin; }
.pg-pass-card { display: flex; gap: 9px; align-items: center; padding: 8px 10px; background: var(--pg-surface); border: 1px solid var(--pg-border); border-radius: 8px; font-weight: 400; cursor: pointer; }
.pg-pass-card:hover { background: var(--pg-hover); }
.pg-pass-card.is-selected { background: var(--pg-accent-soft); border-color: var(--el-color-primary-light-5); }
.pg-pass-card:has(input:focus-visible) { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
.pg-pass-card input { margin: 0; accent-color: var(--el-color-primary); flex: none; }
.pg-pass-details { display: grid; gap: 3px; flex: 1; min-width: 0; }
.pg-pass-name { display: flex; align-items: baseline; flex-wrap: wrap; gap: 3px 8px; color: var(--pg-text); font-size: 13px; overflow-wrap: anywhere; }
.pg-pass-name strong { font-weight: 600; }
.pg-pass-mode { padding: 0 6px; border: 1px solid var(--pg-border); border-radius: 5px; font-size: 11px; color: var(--pg-muted); white-space: nowrap; }
.pg-pass-period { color: var(--pg-muted); font-size: 12px; line-height: 1.4; font-variant-numeric: tabular-nums; }
.pg-pass-deadline { margin: 0 0 12px; color: var(--pg-muted); font-size: 12px; }
.pg-connection-account { color: var(--pg-text); font-weight: 500; overflow-wrap: anywhere; }
.pg-credential-note, .pg-credential-summary { color: var(--pg-muted); font-size: 12px; line-height: 1.6; }
.pg-credential-note { flex-basis: 100%; margin-top: 6px; }
.pg-credential-summary { margin: 0 0 18px; }
.pg-connection-empty { display: grid; gap: 4px; padding: 12px; border-radius: 8px; background: var(--pg-subtle); line-height: 1.6; }
.pg-connection-empty strong { color: var(--pg-text); }
.pg-connection-empty span { color: var(--pg-muted); font-size: 12px; }
.pg-connection-login > h3 + .pg-connection-empty { margin-top: 10px; }
.pg-connect-action { margin-bottom: 0; }
.pg-connect-action .el-button { min-width: 76px; }
.pg-connection-footer { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px; }
.pg-connection-footer .el-button + .el-button { margin-left: 0; }
@media (max-width: 580px) {
  .pg-connection-main.has-approval { grid-template-columns: minmax(0, 1fr); gap: 14px; }
  .has-approval .pg-connection-login { padding: 14px 0 0; border-left: 0; border-top: 1px solid var(--pg-border); }
  .pg-pass-list { max-height: 176px; }
}
.pg-direct-connection { height: 100dvh; display: flex; flex-direction: column; background: var(--pg-surface); }
.pg-direct-empty { margin: auto; }
.pg-direct-connection :deep(.terminal-console) {
  --workspace-toolbar: #282828; --workspace-accent: #7596ff;
  --color-text-1: #eee; --color-text-2: #ddd; --color-text-3: #bbb; --color-text-4: #aaa;
  --color-fill-2: #353535; --color-fill-3: #434343; --color-border-2: #565656;
  --arcoblue-6: 117, 150, 255;
}
.target-group-node { display: flex; align-items: center; gap: 6px; flex: 1; min-width: 0; padding-right: 8px; }
.target-group-icon { flex: none; font-size: 15px; }
.target-group-name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pg-target-content { min-width: 0; }
.pg-target-filter { padding-bottom: 10px; border-bottom: 1px solid var(--pg-border); }
.pg-target-filters { min-width: 0; max-width: 100%; }
/* Keep the button outlines and keyboard focus rings inside the scroll area. */
.pg-target-categories { flex-wrap: nowrap; max-width: 100%; overflow-x: auto; padding: 3px; }
.pg-target-categories :deep(.el-radio-button) { flex: none; }
.pg-target-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; min-width: 0; margin-inline-start: auto; }
.pg-target-actions > .el-button + .el-button { margin-left: 0; }
.pg-target-actions :deep(.el-radio-button__inner) { display: flex; align-items: center; gap: 6px; }
.pg-section-title { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; gap: 10px; }
.pg-section-title h2 { margin: 0; font-size: 14px; font-weight: 600; }
.pg-section-title > span { color: var(--pg-muted); font-size: 12px; }
.pg-target-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(205px, 1fr)); gap: 12px; }
.pg-target-card { border: 1px solid var(--pg-border); border-radius: 8px; padding: 14px; min-width: 0; transition: border-color .15s; }
.pg-target-card:hover { border-color: var(--el-color-primary-light-5); }
.pg-card-top { display: flex; justify-content: space-between; align-items: center; }
.pg-target-card h3 { font-size: 14px; font-weight: 600; margin: 12px 0 6px; overflow-wrap: anywhere; }
.pg-target-card p { font-size: 12px; color: var(--pg-muted); margin: 0 0 10px; }
.pg-target-card > .el-button { width: 100%; margin-top: 12px; }
.pg-connection-hint { display: flex; align-items: flex-start; gap: 8px; font-size: 12px; color: var(--pg-muted); line-height: 1.8; padding: 17px 3px; }
.pg-connection-hint .el-icon { margin-top: 4px; flex-shrink: 0; }
@media (max-width: 800px) {
  .pg-section-title { flex-wrap: wrap; }
}
</style>

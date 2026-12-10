<template>
  <div class="login">
    <div class="pg-login-brand"><img :src="logo" alt="" /><div><strong>全景御维</strong><span>PanoraGate</span></div></div>
    <section class="pg-login-intro"><span class="pg-login-kicker">SECURE ACCESS · VISIBLE OPERATIONS</span><h1>每一次连接，<br />都在掌握之中。</h1><p>统一资源入口，连接主机、数据库与远程桌面。<br />让访问有边界，让操作可追溯。</p><div class="pg-login-features"><span><el-icon><Monitor /></el-icon>统一运维</span><span><el-icon><Lock /></el-icon>精细授权</span><span><el-icon><VideoCamera /></el-icon>全程审计</span></div><div class="pg-login-visual" aria-hidden="true"><div class="pg-login-orbit orbit-one" /><div class="pg-login-orbit orbit-two" /><div class="pg-login-shield"><el-icon><Lock /></el-icon></div><span class="pg-login-node node-one"><el-icon><Monitor /></el-icon></span><span class="pg-login-node node-two"><el-icon><Coin /></el-icon></span><span class="pg-login-node node-three"><el-icon><DocumentChecked /></el-icon></span></div></section>
    <el-form ref="loginRef" :model="loginForm" :rules="loginRules" class="login-form" label-position="top" @submit.prevent="handleLogin">
      <span class="pg-login-form-kicker">欢迎使用全景御维</span><h2 class="title">登录工作台</h2><p class="pg-login-form-description">请输入你的账号信息，开始安全运维。</p>
      <el-form-item prop="username" label="账号">
        <el-input
          v-model="loginForm.username"
          type="text"
          size="large"
          autocomplete="username"
          placeholder="账号"
        >
          <template #prefix><svg-icon icon-class="user" class="el-input__icon input-icon" /></template>
        </el-input>
      </el-form-item>
      <el-form-item prop="password" label="密码">
        <el-input
          v-model="loginForm.password"
          type="password"
          show-password
          size="large"
          autocomplete="current-password"
          placeholder="密码"
        >
          <template #prefix><svg-icon icon-class="password" class="el-input__icon input-icon" /></template>
        </el-input>
      </el-form-item>
      <el-form-item prop="code" v-if="captchaEnabled" label="验证码">
        <el-input
          v-model="loginForm.code"
          size="large"
          auto-complete="off"
          placeholder="验证码"
          style="width: 63%"
        >
          <template #prefix><svg-icon icon-class="validCode" class="el-input__icon input-icon" /></template>
        </el-input>
        <button type="button" class="login-code" aria-label="刷新验证码" @click="getCode"><img :src="codeUrl" class="login-code-img" alt="登录验证码" /></button>
      </el-form-item>
      <el-checkbox v-model="loginForm.rememberMe" style="margin:0px 0px 25px 0px;">记住账号</el-checkbox>
      <el-form-item style="width:100%;">
        <el-button
          :loading="loading"
          size="large"
          type="primary"
          native-type="submit"
          style="width:100%;"
        >
          <span v-if="!loading">登 录</span>
          <span v-else>登 录 中...</span>
        </el-button>
        <div style="float: right;" v-if="register">
          <router-link class="link-type" :to="'/register'">立即注册</router-link>
        </div>
      </el-form-item>
    </el-form>
    <!--  底部  -->
    <div class="el-login-footer">
      <span>{{ footerContent }}</span>
    </div>
  </div>
</template>

<script setup>
import { getCodeImg } from "@/api/login"
import Cookies from "js-cookie"
import useUserStore from '@/store/modules/user'
import defaultSettings from '@/settings'

import logo from '@/assets/logo/panoragate.svg'
const footerContent = defaultSettings.footerContent
const userStore = useUserStore()
const route = useRoute()
const router = useRouter()
const { proxy } = getCurrentInstance()

const loginForm = ref({
  username: "",
  password: "",
  rememberMe: false,
  code: "",
  uuid: ""
})

const loginRules = {
  username: [{ required: true, trigger: "blur", message: "请输入您的账号" }],
  password: [{ required: true, trigger: "blur", message: "请输入您的密码" }],
  code: [{ required: true, trigger: "change", message: "请输入验证码" }]
}

const codeUrl = ref("")
const loading = ref(false)
// 验证码开关
const captchaEnabled = ref(true)
// 注册开关
const register = ref(false)
const redirect = ref(undefined)

watch(route, (newRoute) => {
    redirect.value = newRoute.query && newRoute.query.redirect
}, { immediate: true })

function handleLogin() {
  proxy.$refs.loginRef.validate(valid => {
    if (valid) {
      loading.value = true
      // 仅记住账号；密码交给用户自己的密码管理器
      if (loginForm.value.rememberMe) {
        Cookies.set("username", loginForm.value.username, { expires: 30 })
        Cookies.set("rememberMe", loginForm.value.rememberMe, { expires: 30 })
      } else {
        // 否则移除
        Cookies.remove("username")
        Cookies.remove("password")
        Cookies.remove("rememberMe")
      }
      Cookies.remove("password")
      // 调用action的登录方法
      userStore.login(loginForm.value).then(() => {
        const query = route.query
        const otherQueryParams = Object.keys(query).reduce((acc, cur) => {
          if (cur !== "redirect") {
            acc[cur] = query[cur]
          }
          return acc
        }, {})
        router.push({ path: redirect.value || "/", query: otherQueryParams })
      }).catch(() => {
        loading.value = false
        // 重新获取验证码
        if (captchaEnabled.value) {
          getCode()
        }
      })
    }
  })
}

function getCode() {
  getCodeImg().then(res => {
    captchaEnabled.value = res.captchaEnabled === undefined ? true : res.captchaEnabled
    if (captchaEnabled.value) {
      codeUrl.value = "data:image/gif;base64," + res.img
      loginForm.value.uuid = res.uuid
    }
  })
}

function getCookie() {
  const username = Cookies.get("username")
  Cookies.remove("password")
  const rememberMe = Cookies.get("rememberMe")
  loginForm.value = {
    username: username === undefined ? loginForm.value.username : username,
    password: "",
    code: "",
    uuid: "",
    rememberMe: rememberMe === undefined ? false : rememberMe === "true"
  }
}

getCode()
getCookie()
</script>

<style lang="scss" scoped>
.login { display: grid; grid-template-columns: 1.2fr 1fr; align-items: center; min-height: 100vh; min-height: 100dvh; padding: 110px max(7vw, 30px) 90px; gap: 70px; background: linear-gradient(115deg, var(--pg-accent-soft), var(--pg-canvas) 60%); overflow: auto; position: relative; }
.pg-login-brand { position: absolute; top: 38px; left: max(7vw, 30px); display: flex; gap: 12px; align-items: center; }
.pg-login-brand img { width: 40px; height: 40px; }
.pg-login-brand strong { font-size: 19px; letter-spacing: 2px; display: block; font-weight: 650; }
.pg-login-brand span { display: block; font-size: 10px; color: var(--pg-muted); letter-spacing: 2px; margin-top: 5px; }
.pg-login-intro { position: relative; max-width: 620px; padding-bottom: 210px; }
.pg-login-kicker { color: var(--el-color-primary); font-size: 10px; letter-spacing: 2px; }
.pg-login-intro h1 { font-size: clamp(32px, 3.5vw, 51px); line-height: 1.45; font-weight: 650; letter-spacing: -1.6px; margin: 22px 0; }
.pg-login-intro > p { color: var(--pg-muted); font-size: 14px; line-height: 2; }
.pg-login-features { display: flex; gap: 26px; font-size: 12px; color: var(--pg-muted); margin-top: 28px; }
.pg-login-features > span { display: flex; align-items: center; gap: 7px; }
.pg-login-features .el-icon { color: var(--el-color-primary); font-size: 15px; }
.pg-login-visual { position: absolute; width: 330px; height: 180px; bottom: 0; left: 20px; }
.pg-login-orbit { border: 1px solid color-mix(in srgb, var(--el-color-primary) 15%, transparent); border-radius: 50%; position: absolute; inset: 15px 0; transform: rotate(-15deg); }
.orbit-two { inset: -6px 40px; transform: rotate(32deg); }
.pg-login-shield { position: absolute; left: 132px; top: 43px; width: 76px; height: 82px; border-radius: 20px 20px 33px 33px; display: grid; place-items: center; color: var(--el-color-primary); background: var(--pg-surface); border: 1px solid var(--pg-border); box-shadow: 0 12px 35px rgb(36 99 235 / 9%); font-size: 33px; }
.pg-login-node { position: absolute; display: grid; place-items: center; width: 39px; height: 39px; background: var(--pg-surface); border: 1px solid var(--pg-border); border-radius: 9px; color: var(--pg-muted); font-size: 19px; }
.node-one { top: 46px; left: 0; } .node-two { top: 4px; right: 12px; } .node-three { bottom: 4px; right: 21px; }
.login-form { border: 1px solid var(--pg-border); border-radius: 14px; background: var(--pg-surface); padding: 38px 40px 30px; width: 100%; max-width: 430px; justify-self: end; box-shadow: 0 15px 60px rgb(27 45 77 / 5%); }
.pg-login-form-kicker { font-size: 12px; color: var(--pg-muted); }
.title { font-size: 26px; font-weight: 600; margin: 12px 0; color: var(--pg-text); }
.pg-login-form-description { font-size: 12px; color: var(--pg-muted); margin: 0 0 30px; line-height: 1.8; }
.login-form :deep(.el-form-item__label) { font-size: 12px; color: var(--pg-text); padding-bottom: 7px; line-height: 1.5; }
.login-form :deep(.el-input) { height: 42px; --el-input-height: 42px; }
.login-form :deep(.el-input__wrapper) { border-radius: 6px; min-height: 42px; height: 42px; }
.login-form :deep(.el-input__inner) { height: 40px; }
.login-form :deep(.el-input__inner) { font-size: 13px; }
.login-form :deep(.el-form-item) { margin-bottom: 23px; }
.login-form :deep(.el-form-item.is-required > .el-form-item__label::before) { display: none; }
.input-icon { color: var(--pg-muted); margin-right: 4px; }
.login-code { width: 33%; height: 40px; margin-left: auto; border: 1px solid var(--pg-border); border-radius: 6px; cursor: pointer; overflow: hidden; background: #fff; padding: 0; }
.login-code-img { width: 100%; height: 100%; object-fit: contain; }
.el-login-footer { position: absolute; bottom: 26px; width: 100%; left: 0; text-align: center; color: var(--pg-muted); font-size: 11px; letter-spacing: 1px; }
@media (max-width: 1000px) { .login { gap: 30px; padding-left: 30px; padding-right: 30px; } .pg-login-intro { padding-bottom: 190px; } .login-form { padding: 30px; } .pg-login-brand { left: 30px; } .pg-login-features { gap: 15px; } }
@media (max-width: 767px) { .login { grid-template-columns: minmax(0, 1fr); padding: 125px 20px 70px; } .pg-login-intro { display: none; } .login-form { justify-self: center; padding: 28px 24px; } .pg-login-brand { top: 40px; left: 50%; transform: translateX(-50%); white-space: nowrap; } .el-login-footer { bottom: 20px; } }
</style>

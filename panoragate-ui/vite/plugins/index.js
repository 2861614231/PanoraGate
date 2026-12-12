import { readFileSync } from 'node:fs'
import vue from '@vitejs/plugin-vue'

import createAutoImport from './auto-import'
import createSvgIcon from './svg-icon'
import createCompression from './compression'
import createSetupExtend from './setup-extend'

function projectLicenseAssets() {
  return {
    name: 'panoragate-project-licenses',
    generateBundle() {
      for (const fileName of ['LICENSE', 'LICENSES/RuoYi-MIT.txt']) {
        const source = readFileSync(new URL(`../../../${fileName}`, import.meta.url))
        this.emitFile({ type: 'asset', fileName, source })
      }
    }
  }
}

export default function createVitePlugins(viteEnv, isBuild = false) {
  const vitePlugins = [vue()]
  vitePlugins.push(createAutoImport())
  vitePlugins.push(createSetupExtend())
  vitePlugins.push(createSvgIcon(isBuild))
  isBuild && vitePlugins.push(projectLicenseAssets(), ...createCompression(viteEnv))
  return vitePlugins
}

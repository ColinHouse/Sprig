import DefaultTheme from 'vitepress/theme'
import { dataSymbol, useData, type Theme } from 'vitepress'
import { computed, defineComponent, h, provide } from 'vue'
import './custom.css'

export default {
  extends: DefaultTheme,
  Layout: defineComponent({
    setup() {
      const data = useData()
      // Generated reference and project pages only exist in English. Keep
      // chapter-for-chapter navigation for every hand-written pair.
      const landing = computed(() => {
        const path = data.page.value.relativePath
        if (path.startsWith('en/reference/') && path !== 'en/reference/index.md') return '/reference/'
        if (path.startsWith('en/project/') && path !== 'en/project/release-status.md') return '/project/release-status'
        return ''
      })
      provide(dataSymbol, {
        ...data,
        theme: computed(() => landing.value ? { ...data.theme.value, i18nRouting: false } : data.theme.value),
        site: computed(() => {
          const site = data.site.value
          if (!landing.value) return site
          const root = { ...site.locales.root, link: landing.value }
          return { ...site, locales: { ...site.locales, root } }
        }),
        hash: computed(() => {
          if (landing.value || !data.hash.value) return ''
          const ids = data.frontmatter.value.translatedSections
          if (!ids) return ''
          try {
            const id = ids[decodeURIComponent(data.hash.value.slice(1))]
            return typeof id === 'string' ? '#' + encodeURIComponent(id) : ''
          } catch {
            return '' // Malformed percent escape in a pasted URL.
          }
        })
      })
      return () => h(DefaultTheme.Layout)
    }
  })
} satisfies Theme

// what the clip screen needs from chrome, gathered before it starts: the tab the popup was
// opened on, the text selected on it, and the mogul to talk to. popup.js (the compose
// screen, kotlin compiled to wasm) reads them from globalThis.mogulClip.

// the mogul to talk to is the one host the manifest grants access to: the local stack in
// the repo's manifest.json, production in the build bin/extension.sh makes for the store
function serverFromManifest() {
    const hosts = chrome.runtime.getManifest().host_permissions || []
    if (hosts.length !== 1)
        throw new Error(`manifest.json should grant exactly one host, not ${hosts.length}.`)
    return new URL(hosts[0].replace(/\*$/, '')).origin
}

// what the user has selected on the page becomes the starting text of the note. this
// can't run on chrome:// pages, the web store, and the like; that's fine, the note just
// starts out empty
async function selectedText(tabId) {
    try {
        const [result] = await chrome.scripting.executeScript({
            target: {tabId},
            func: () => window.getSelection().toString(),
        })
        return (result && result.result || '').trim()
    } catch (e) {
        return ''
    }
}

async function start() {
    const [tab] = await chrome.tabs.query({active: true, currentWindow: true})
    globalThis.mogulClip = {
        server: serverFromManifest(),
        title: tab && tab.title || '',
        url: tab && tab.url || '',
        selection: tab ? await selectedText(tab.id) : '',
        // the popup closes the moment it loses focus, taking anything typed with it: the
        // screen keeps a draft per page here until it's saved
        loadDraft: async (key) => (await chrome.storage.session.get(key))[key] || null,
        saveDraft: (key, value) => chrome.storage.session.set({[key]: value}),
        clearDraft: (key) => chrome.storage.session.remove(key),
        openStudio: async () => {
            await chrome.tabs.create({url: globalThis.mogulClip.server})
            window.close()
        },
    }
    const screen = document.createElement('script')
    screen.src = 'popup.js'
    document.body.appendChild(screen)
}

start().catch((e) => {
    document.body.textContent = e.message
})

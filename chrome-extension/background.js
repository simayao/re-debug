chrome.runtime.onMessage.addListener((message, sender) => {
  if (!sender.url || !sender.url.startsWith(chrome.runtime.getURL('')) || message.type !== 'watch') return;
  chrome.scripting.executeScript({
    target: {tabId: message.tabId}, world: 'MAIN', files: ['vue-components.js']
  }, () => { void chrome.runtime.lastError; });
  if (message.refresh) return;
  const id = 'redebug-clicks-' + message.tabId;
  chrome.scripting.getRegisteredContentScripts({ids: [id]}, scripts => {
    if (chrome.runtime.lastError || scripts.length) return;
    chrome.scripting.registerContentScripts([{
      id, matches: [message.pattern], js: ['clicks.js'], runAt: 'document_start',
      persistAcrossSessions: false
    }], () => { void chrome.runtime.lastError; });
  });
  chrome.scripting.executeScript({target: {tabId: message.tabId}, files: ['clicks.js']},
    () => { void chrome.runtime.lastError; });
});
chrome.tabs.onRemoved.addListener(tabId => {
  chrome.scripting.unregisterContentScripts({ids: ['redebug-clicks-' + tabId]},
    () => { void chrome.runtime.lastError; });
});

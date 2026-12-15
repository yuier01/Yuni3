import { request } from './request'

const post = (path, body = {}) => request(`/admin/adapter${path}`, {
  method: 'POST',
  body: JSON.stringify(body),
})

export function getAdapterList() {
  return post('/list')
}

export function getAdapterStatus(instanceId) {
  return post('/status', { instance_id: instanceId })
}

export function addAdapter(payload) {
  return post('/add', {
    instance_id: payload.instanceId,
    protocol_type: payload.protocolType,
    bot_id: payload.botId,
    configuration: payload.configuration,
  })
}

export function updateAdapter(payload) {
  return post('/update', {
    instance_id: payload.instanceId,
    expected_revision: payload.expectedRevision,
    configuration: payload.configuration,
  })
}

export function startAdapter(instanceId) {
  return post('/start', { instance_id: instanceId })
}

export function stopAdapter(instanceId) {
  return post('/stop', { instance_id: instanceId })
}

export function deleteAdapter(instanceId) {
  return post('/delete', { instance_id: instanceId })
}

export function getAdapterArtifacts() {
  return post('/artifact/list')
}

export function installAdapterArtifact(jarBase64) {
  return post('/artifact/install', { jar_base64: jarBase64 })
}

export function activateAdapterArtifact(digest) {
  return post('/artifact/activate', { digest })
}

export function uninstallAdapterArtifact(digest) {
  return post('/artifact/uninstall', { digest })
}

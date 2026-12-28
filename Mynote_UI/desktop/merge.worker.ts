import { merge } from '../src/sync/merge'
self.onmessage = ({ data }) => self.postMessage(merge(data.base, data.local, data.remote, data.choices))

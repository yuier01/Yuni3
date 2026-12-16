<script setup>
import { computed, ref, watch } from 'vue'
import {
  faceImgUrl,
  imageCandidates,
  imageSubType,
  isImageSegment,
  isQqFace,
  linkUrl,
  mediaUrl,
  normalizeMessageSegments,
  parseJsonCard,
  segmentData,
  segmentText,
  videoPoster,
} from '../utils/messages'

const props = defineProps({
  segments: { type: Array, default: () => [] },
  plainText: { type: Boolean, default: true },
  message: { type: String, default: '' },
})

const emit = defineEmits(['imgClick', 'refresh'])

const displaySegments = computed(() => {
  const normalized = normalizeMessageSegments({ segments: props.segments, message: props.message })
  if (normalized.length) return normalized
  if (!props.plainText && props.message) {
    return [{ type: 'text', data: { text: props.message } }]
  }
  return []
})

const failedImages = ref({})
const failedFaces = ref({})

watch(displaySegments, () => {
  failedImages.value = {}
  failedFaces.value = {}
})

function imageSrc(segment, index) {
  const candidates = imageCandidates(segment)
  return candidates[failedImages.value[index] || 0] || ''
}

function onImageError(index) {
  failedImages.value = { ...failedImages.value, [index]: (failedImages.value[index] || 0) + 1 }
}

function onFaceError(index) {
  failedFaces.value = { ...failedFaces.value, [index]: true }
}

function isFaceImage(segment) {
  const data = segmentData(segment)
  const subType = imageSubType(segment)
  return subType === 1 || subType === 7 || data.asface === true
}

function card(segment) {
  return parseJsonCard(segment)
}
</script>

<template>
  <!-- 纯文本：直接显示 -->
  <p v-if="plainText" class="whitespace-pre-wrap break-words">{{ message }}</p>

  <!-- 混合消息：逐段渲染 -->
  <div v-else class="space-y-1">
    <template v-for="(seg, i) in displaySegments" :key="i">
      <!-- 图片 / 商城表情图片 -->
      <div v-if="isImageSegment(seg)" class="inline-block max-w-full">
        <img
          v-if="imageSrc(seg, i)"
          :src="imageSrc(seg, i)"
          :class="[
            'block max-w-48 max-h-48 rounded-lg cursor-pointer hover:opacity-90 transition-opacity',
            isFaceImage(seg) ? 'max-h-28' : ''
          ]"
          :alt="segmentData(seg).summary || '图片'"
          referrerpolicy="no-referrer"
          loading="lazy"
          @click="emit('imgClick', imageSrc(seg, i))"
          @error="onImageError(i)"
        />
        <span
          v-else
          class="inline-flex flex-wrap items-center gap-1.5 rounded-lg bg-black/5 px-2 py-1 text-xs opacity-80"
        >
          {{ segmentText(seg) }}
          <button
            type="button"
            class="underline underline-offset-2 hover:opacity-70"
            title="重新获取图片地址"
            @click="emit('refresh')"
          >重新加载</button>
        </span>
      </div>

      <!-- QQ 表情（小黄脸 APNG） -->
      <img
        v-else-if="isQqFace(seg) && !failedFaces[i]"
        :src="faceImgUrl(segmentData(seg).id)"
        class="w-6 h-6 inline-block align-middle"
        :alt="`表情#${segmentData(seg).id}`"
        referrerpolicy="no-referrer"
        loading="lazy"
        @error="onFaceError(i)"
      />

      <!-- 视频 -->
      <video
        v-else-if="seg.type === 'video' && mediaUrl(seg, 'video')"
        :src="mediaUrl(seg, 'video')"
        :poster="videoPoster(seg) || undefined"
        controls
        preload="metadata"
        class="block max-w-full max-h-64 rounded-lg"
      >[视频]</video>

      <!-- 语音 -->
      <audio
        v-else-if="seg.type === 'record' && mediaUrl(seg, 'record')"
        :src="mediaUrl(seg, 'record')"
        controls
        preload="none"
        class="block max-w-full"
      >[语音]</audio>

      <!-- 文件 -->
      <a
        v-else-if="seg.type === 'file' && linkUrl(seg)"
        :href="linkUrl(seg)"
        target="_blank"
        rel="noopener noreferrer"
        class="inline-block break-all underline underline-offset-2 hover:opacity-80"
      >{{ segmentText(seg) }}</a>

      <!-- 分享 / 音乐 -->
      <a
        v-else-if="(seg.type === 'share' || seg.type === 'music') && linkUrl(seg)"
        :href="linkUrl(seg)"
        target="_blank"
        rel="noopener noreferrer"
        class="inline-block break-all underline underline-offset-2 hover:opacity-80"
      >{{ segmentText(seg) }}</a>

      <!-- JSON 卡片：至少展示可读的标题与摘要，有链接时可直接打开 -->
      <div
        v-else-if="seg.type === 'json'"
        class="max-w-sm rounded-xl border border-black/10 bg-white/95 px-3 py-2 text-left text-slate-800"
      >
        <template v-if="card(seg).title">
          <a
            v-if="card(seg).url"
            :href="card(seg).url"
            target="_blank"
            rel="noopener noreferrer"
            class="block hover:opacity-80"
          >
            <span class="block text-sm font-medium break-words">{{ card(seg).title }}</span>
            <span v-if="card(seg).desc" class="mt-0.5 block text-xs text-slate-500 break-words">{{ card(seg).desc }}</span>
          </a>
          <template v-else>
            <span class="block text-sm font-medium break-words">{{ card(seg).title }}</span>
            <span v-if="card(seg).desc" class="mt-0.5 block text-xs text-slate-500 break-words">{{ card(seg).desc }}</span>
          </template>
        </template>
        <span v-else>[卡片消息]</span>
      </div>

      <!-- 文本与其他类型 -->
      <span v-else class="whitespace-pre-wrap break-words">{{ segmentText(seg) }}</span>
    </template>
  </div>
</template>

package main

// 认字页的两件「要花钱、要凭据」的事, 都放服务端做:
//
//   1. 大模型造句: 用今天的字给小孩造一句短句（OpenAI 兼容接口, 比如 DeepSeek / 豆包）
//   2. 豆包语音合成: 把「字」和「句子」读出来（v3 单向流式 HTTP 接口, 不用 WebSocket）
//
// 为什么不在电视上做: 凭据不上设备; 结果按字缓存 —— 同一个字/同一句话只花钱一次,
// 之后电视拿到的是本地文件, 断网也能放。
//
// 环境变量（都不设也能跑, 只是这两个接口回 503, 电视那边会退化成"只显示文字"）:
//   TVGUARD_LLM_URL      OpenAI 兼容的 base, 例如 https://api.deepseek.com/v1
//   TVGUARD_LLM_KEY      对应 key
//   TVGUARD_LLM_MODEL    默认 deepseek-chat
//   TVGUARD_TTS_APPID        豆包语音的 App ID
//   TVGUARD_TTS_ACCESS_KEY   豆包语音的 Access Key
//   TVGUARD_TTS_RESOURCE     默认 volc.service_type.10029
//   TVGUARD_TTS_SPEAKER      默认 zh_female_vv_uranus_bigtts（微微 2.0）
//
// 缓存目录: TVGUARD_DATA 所在目录下 voice/<hash>.mp3 与 sentences.json。

import (
	"bufio"
	"bytes"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const ttsEndpoint = "https://openspeech.bytedance.com/api/v3/tts/unidirectional"

type voiceStore struct {
	dir      string // 缓存目录
	llmURL   string
	llmKey   string
	llmModel string
	ttsAppID string
	ttsKey   string
	ttsRes   string
	ttsVoice string
	client   *http.Client

	mu        sync.Mutex
	sentences map[string]string
}

func newVoiceStore(dataFile string) *voiceStore {
	dir := filepath.Join(filepath.Dir(dataFile), "voice")
	store := &voiceStore{
		dir:       dir,
		llmURL:    strings.TrimRight(os.Getenv("TVGUARD_LLM_URL"), "/"),
		llmKey:    os.Getenv("TVGUARD_LLM_KEY"),
		llmModel:  envOr("TVGUARD_LLM_MODEL", "deepseek-chat"),
		ttsAppID:  os.Getenv("TVGUARD_TTS_APPID"),
		ttsKey:    os.Getenv("TVGUARD_TTS_ACCESS_KEY"),
		ttsRes:    os.Getenv("TVGUARD_TTS_RESOURCE"), // 空 = 按音色自动选，见 resourceFor
		ttsVoice:  envOr("TVGUARD_TTS_SPEAKER", "zh_female_vv_uranus_bigtts"),
		client:    &http.Client{Timeout: 40 * time.Second},
		sentences: map[string]string{},
	}
	_ = os.MkdirAll(dir, 0o755)
	// 句子缓存是个小 JSON（字 → 句子），直接整份load/save
	if raw, err := os.ReadFile(filepath.Join(dir, "sentences.json")); err == nil {
		_ = json.Unmarshal(raw, &store.sentences)
	}
	return store
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

/**
 * resource id 必须和音色是同一代，否则豆包回 45000010 load grant not found：
 *   · *_uranus_bigtts → 语音合成 2.0（seed-tts-2.0）
 *   · *_moon_bigtts   → 1.0（volc.service_type.10029，老控制台那批）
 * 手工设了 TVGUARD_TTS_RESOURCE 就以它为准。
 */
func (v *voiceStore) resourceFor(speaker string) string {
	if v.ttsRes != "" {
		return v.ttsRes
	}
	if strings.Contains(speaker, "_moon_") || strings.Contains(speaker, "_mars_") {
		return "volc.service_type.10029"
	}
	return "seed-tts-2.0"
}

// ── 造句 ─────────────────────────────────────────────────────────────

func (v *voiceStore) sentence(word string) (string, error) {
	v.mu.Lock()
	if s, ok := v.sentences[word]; ok {
		v.mu.Unlock()
		return s, nil
	}
	v.mu.Unlock()
	if v.llmURL == "" || v.llmKey == "" {
		return "", errors.New("服务端没配大模型（TVGUARD_LLM_URL / TVGUARD_LLM_KEY）")
	}

	text, err := v.askLLM(word, "")
	if err != nil {
		return "", err
	}
	if !strings.Contains(text, word) {
		// 模型把字写丢了：2026-10-01 实测「足」被写成「脚」、「令」被写成「让」。
		// 老代码在这拼「字，」+ 句子，电视就念出「令，下雨了…」这种话。现在
		// 带着上一句重写一次；还不行就报错让电视跳过例句 —— 只读字和笔画，
		// 比念一句垃圾强，也不会把坏句写进缓存。
		log.Printf("造句 %q 没写进这个字，重写一次（上一句 %q）", word, truncate(text, 40))
		text, err = v.askLLM(word, text)
		if err != nil {
			return "", err
		}
		if !strings.Contains(text, word) {
			return "", fmt.Errorf("大模型两次都没把「%s」写进句子: %q", word, truncate(text, 40))
		}
	}

	v.mu.Lock()
	v.sentences[word] = text
	raw, _ := json.MarshalIndent(v.sentences, "", "  ")
	_ = os.WriteFile(filepath.Join(v.dir, "sentences.json"), raw, 0o644)
	v.mu.Unlock()
	return text, nil
}

// askLLM 调一次大模型造句。previous 不为空 = 上一句没过校验，带着它让模型重写。
//
// 提示词 2026-10-01 收紧过一轮：原来只要求「不超过 14 个字 + 大班能懂」，
// 结果「目」造出「妈妈用目看着我笑」、「二」造出「我和弟弟吃了二块小饼干」。
// 毛病出在字表里有一批不能单独成词的字（目/耳/鼻/舌/力/毛/皮/一~万），
// 只给长度和难度两个约束，模型就只能硬凑。现在补上：允许放进常用词语、
// 要求口语自然、数量词用「两」、给正例。改这里记得清 sentences.json，
// 不然旧句子按字命中缓存，新提示词永远不生效。
func (v *voiceStore) askLLM(word, previous string) (string, error) {
	user := fmt.Sprintf(
		"用「%s」写一句给小朋友听的例句。\n"+
			"要求：\n"+
			"1) 像大人平时对小孩说话那样自然顺口，不要为了用上这个字而生造搭配、硬凑情景。\n"+
			"2) 这个字可以出现在常用词语里（「目」写成「题目」「目光」都行），"+
			"但不要把它当成单独的词语硬用。\n"+
			"3) 句子里必须有「%s」这个字，要原样写进去，不能换成意思差不多的别的字"+
			"（拿「足」造句就写「足球」「满足」，别写成「脚」；拿「令」造句就写「命令」"+
			"「口令」，别写成「让」）。\n"+
			"4) 不超过 20 个字，能短就短。\n"+
			"5) 用幼儿园大班能懂的字词，内容贴近小朋友生活（吃饭、上学、玩耍、天气、家里人）。\n"+
			"6) 要合常理：数量和场景正常，不写「奶奶给我一千块糖」这种话。\n"+
			"7) 数词接量词时用「两」不用「二」（写「两块饼干」，不写「二块饼干」）。\n"+
			"8) 只输出句子本身，不要引号、不要拼音、不要解释。\n"+
			"例句参考：目 → 这道题目我一下子就做完了。\n"+
			"二 → 今天是星期二，我要去上学。\n"+
			"耳 → 小兔子的耳朵长长的。", word, word)
	if previous != "" {
		user = fmt.Sprintf("你刚才写的是「%s」，里面没有「%s」这个字。请重写一句，"+
			"必须把「%s」原样写进句子，也不要换成意思相近的别的字。\n\n%s",
			previous, word, word, user)
	}
	payload := map[string]any{
		"model":       v.llmModel,
		"temperature": 0.9,
		"messages": []map[string]string{
			{"role": "system", "content": "你是给 5~7 岁小朋友写识字卡片的老师。" +
				"你写的例句要念给小朋友听，所以必须像大人平时对小孩说话那样自然。"},
			{"role": "user", "content": user},
		},
	}
	body, _ := json.Marshal(payload)
	req, err := http.NewRequest(http.MethodPost, v.llmURL+"/chat/completions", bytes.NewReader(body))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+v.llmKey)
	resp, err := v.client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("大模型返回 %d: %s", resp.StatusCode, truncate(string(raw), 200))
	}
	var parsed struct {
		Choices []struct {
			Message struct {
				Content string `json:"content"`
			} `json:"message"`
		} `json:"choices"`
	}
	if err := json.Unmarshal(raw, &parsed); err != nil || len(parsed.Choices) == 0 {
		return "", fmt.Errorf("大模型返回看不懂: %s", truncate(string(raw), 200))
	}
	text := strings.TrimSpace(parsed.Choices[0].Message.Content)
	text = strings.Trim(text, "\"'“”‘’。 \n\t")
	if text == "" {
		return "", errors.New("大模型给了空句子")
	}
	return text, nil
}

// ── 语音合成 ─────────────────────────────────────────────────────────

func (v *voiceStore) audio(text string) ([]byte, error) {
	return v.audioAs(text, "")
}

/** speaker 为空就用默认音色；试音色时可以临时指定（缓存键带音色，不会串台） */
func (v *voiceStore) audioAs(text, speakerOverride string) ([]byte, error) {
	if text == "" {
		return nil, errors.New("text 为空")
	}
	speaker := v.ttsVoice
	if speakerOverride != "" {
		speaker = speakerOverride
	}
	resource := v.resourceFor(speaker)
	// 缓存键带格式版本：换成 WAV 之后旧 MP3 缓存不会被复用（电视对 24k 单声道 MP3 不认）
	sum := sha1.Sum([]byte("pcm24-wav|" + speaker + "|" + text))
	file := filepath.Join(v.dir, hex.EncodeToString(sum[:])+".wav")
	if raw, err := os.ReadFile(file); err == nil && len(raw) > 0 {
		return raw, nil // 缓存命中：不再花钱
	}
	if v.ttsAppID == "" || v.ttsKey == "" {
		return nil, errors.New("服务端没配豆包语音（TVGUARD_TTS_APPID / TVGUARD_TTS_ACCESS_KEY）")
	}

	payload := map[string]any{
		"user": map[string]string{"uid": "tvguard"},
		"req_params": map[string]any{
			"text":    text,
			"speaker": speaker,
			"audio_params": map[string]any{
				"format":      "pcm", // 原始 PCM，回来自己套 WAV 头（兼容性最好）
				"sample_rate": 24000,
			},
		},
	}
	body, _ := json.Marshal(payload)
	req, err := http.NewRequest(http.MethodPost, ttsEndpoint, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	// 注意：语音合成用 X-Api-App-Id，语音识别才是 X-Api-App-Key ——
	// 写错的话豆包回 45000010 load grant not found（在这上面栽过一次）
	req.Header.Set("X-Api-App-Id", v.ttsAppID)
	req.Header.Set("X-Api-Access-Key", v.ttsKey)
	req.Header.Set("X-Api-Resource-Id", resource)
	req.Header.Set("X-Api-Connect-Id", fmt.Sprintf("tvguard-%d", time.Now().UnixNano()))
	req.Header.Set("X-Api-Request-Id", fmt.Sprintf("tvguard-%d", time.Now().UnixNano()))
	resp, err := v.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()

	// 单向流式: 一行一个 JSON, 音频分片是 base64 放在 data 里
	scanner := bufio.NewScanner(resp.Body)
	scanner.Buffer(make([]byte, 0, 64*1024), 8*1024*1024)
	var audio bytes.Buffer
	var lastErr string
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" || line == "data: [DONE]" || line == "[DONE]" {
			continue
		}
		line = strings.TrimPrefix(line, "data: ")
		var chunk struct {
			Data   string `json:"data"`
			Code   int    `json:"code"`
			Msg    string `json:"message"`
			Header struct {
				Code    int    `json:"code"`
				Message string `json:"message"`
			} `json:"header"`
		}
		if err := json.Unmarshal([]byte(line), &chunk); err != nil {
			continue
		}
		if chunk.Header.Code != 0 {
			lastErr = fmt.Sprintf("豆包 %d: %s", chunk.Header.Code, chunk.Header.Message)
		}
		if chunk.Code != 0 {
			lastErr = fmt.Sprintf("豆包 %d: %s", chunk.Code, chunk.Msg)
		}
		if chunk.Data != "" {
			if raw, err := base64.StdEncoding.DecodeString(chunk.Data); err == nil {
				audio.Write(raw)
			}
		}
	}
	if audio.Len() == 0 {
		if lastErr == "" {
			lastErr = fmt.Sprintf("豆包没返回音频（HTTP %d）", resp.StatusCode)
		}
		return nil, errors.New(lastErr)
	}
	raw := wrapWav(audio.Bytes(), 24000)
	tmp := file + fmt.Sprintf(".%d.tmp", time.Now().UnixNano())
	if err := os.WriteFile(tmp, raw, 0o644); err == nil {
		_ = os.Rename(tmp, file) // 原子落盘, 半截文件不会当缓存用
	}
	return raw, nil
}

/** 给 16bit 单声道 PCM 套一个标准 WAV 头（电视/手机都认） */
func wrapWav(pcm []byte, sampleRate int) []byte {
	const channels = 1
	const bitsPerSample = 16
	byteRate := sampleRate * channels * bitsPerSample / 8
	blockAlign := channels * bitsPerSample / 8
	header := make([]byte, 44)
	copy(header[0:], "RIFF")
	binary.LittleEndian.PutUint32(header[4:], uint32(36+len(pcm)))
	copy(header[8:], "WAVEfmt ")
	binary.LittleEndian.PutUint32(header[16:], 16) // fmt 块长度
	binary.LittleEndian.PutUint16(header[20:], 1)  // PCM
	binary.LittleEndian.PutUint16(header[22:], channels)
	binary.LittleEndian.PutUint32(header[24:], uint32(sampleRate))
	binary.LittleEndian.PutUint32(header[28:], uint32(byteRate))
	binary.LittleEndian.PutUint16(header[32:], uint16(blockAlign))
	binary.LittleEndian.PutUint16(header[34:], bitsPerSample)
	copy(header[36:], "data")
	binary.LittleEndian.PutUint32(header[40:], uint32(len(pcm)))
	return append(header, pcm...)
}

// ── HTTP 接口 ────────────────────────────────────────────────────────

func (s *Server) handleSentence(w http.ResponseWriter, r *http.Request) {
	if !s.authorize(r, r.URL.Query().Get("token")) {
		s.fail(w, r, http.StatusForbidden, "token")
		return
	}
	word := strings.TrimSpace(r.URL.Query().Get("w"))
	if word == "" {
		word = strings.TrimSpace(r.FormValue("w")) // 电视那边走 POST 表单
	}
	if word == "" {
		s.fail(w, r, http.StatusBadRequest, "缺少 w（要造句的字）")
		return
	}
	text, err := s.voice.sentence(word)
	if err != nil {
		s.fail(w, r, http.StatusServiceUnavailable, err.Error())
		return
	}
	// 电视/手机两个 App 拿的是 ?format=text（key=value），和 /api/config 一套约定
	if wantsText(r) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		io.WriteString(w, "ok=1\nword="+word+"\nsentence="+text+"\n")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "word": word, "sentence": text})
}

func (s *Server) handleVoice(w http.ResponseWriter, r *http.Request) {
	if !s.authorize(r, r.URL.Query().Get("token")) {
		s.fail(w, r, http.StatusForbidden, "token")
		return
	}
	text := strings.TrimSpace(r.URL.Query().Get("text"))
	if text == "" {
		text = strings.TrimSpace(r.URL.Query().Get("w"))
	}
	raw, err := s.voice.audioAs(text, strings.TrimSpace(r.URL.Query().Get("speaker")))
	if err != nil {
		s.fail(w, r, http.StatusServiceUnavailable, err.Error())
		return
	}
	w.Header().Set("Content-Type", "audio/wav")
	w.Header().Set("Cache-Control", "public, max-age=604800")
	_, _ = w.Write(raw)
}

func truncate(s string, n int) string {
	if len(s) <= n {
		return s
	}
	return s[:n] + "…"
}

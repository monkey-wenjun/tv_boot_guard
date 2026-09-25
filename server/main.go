// 电视看护 · 云端配置服务
//
// 手机写配置 -> 这里存 -> 电视定时来读。只用 Go 标准库, 编译出来是单个静态
// 二进制, 服务器上不需要装任何运行时。
//
// 接口(都在 /api 下, token 放 ?token= 或 X-TvGuard-Token 头里):
//
//	GET  /api/config?token=<设备口令>     电视读配置
//	POST /api/config?token=<家长口令>     手机写配置(可以只传要改的项)
//	POST /api/state?token=<设备口令>      电视上报自己的状态
//	GET  /api/state?token=<家长口令>      手机看电视的状态
//	GET  /healthz                         存活探测, 不需要口令
//
// 默认返回 JSON; 两端 App 用 ?format=text 拿 key=value 纯文本(和局域网接口一致)。
//
// 配置项: session(单次分钟) / daily(每日分钟, 0=不限) / cooldown(间隔分钟)
//
//	word(今天要认的字, 空=随机) / name(提醒里显示的名字)
//
// 环境变量:
//
//	TVGUARD_PORT         监听端口(默认 8080)
//	TVGUARD_BIND         监听地址(默认 0.0.0.0)
//	TVGUARD_DATA         数据文件(默认 /var/lib/tvguard/data.json)
//	TVGUARD_ADMIN_TOKEN  家长口令(手机写配置, 必填)
//	TVGUARD_DEVICE_TOKEN 设备口令(电视读配置/上报状态, 必填)
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// Config 是家长能改的那几项
type Config struct {
	Session   int    `json:"session"`
	Daily     int    `json:"daily"`
	Cooldown  int    `json:"cooldown"`
	Word      string `json:"word"`
	Name      string `json:"name"`
	StudyWait int    `json:"study_wait"`
}

// State 是电视上报的运行状态(自由字段, 手机端拿来显示)
type State map[string]string

// Data 是落盘的全部内容
type Data struct {
	Version      int64  `json:"version"`
	Config       Config `json:"config"`
	State        State  `json:"state"`
	StateUpdated int64  `json:"state_updated"`
	// 字库轮换(见 words.go): Words 顺序即由简到难的学习顺序;
	// 从 WordStart 那天起每天前进一格, WordOffset 是起始下标。
	Words      []string `json:"words"`
	WordStart  string   `json:"word_start"`
	WordOffset int      `json:"word_offset"`
	// 服务端自己用的轮换状态: CurrentDate 是已翻到的日期,
	// ServedWord 是已通知电视的字 —— 两个字不等就说明电视该来取新配置了。
	CurrentDate string `json:"current_date"`
	ServedWord  string `json:"served_word"`
}

func defaultData() Data {
	return Data{
		Version: 0,
		Config: Config{
			Session:   15,
			Daily:     30,
			Cooldown:  30,
			Word:      "",
			Name:      "小宇",
			StudyWait: 60,
		},
		State: State{},
	}
}

// Store 负责读写数据文件, 带锁 + 原子替换
type Store struct {
	mu   sync.Mutex
	path string
}

func (s *Store) load() Data {
	data := defaultData()
	raw, err := os.ReadFile(s.path)
	if err != nil {
		if !errors.Is(err, os.ErrNotExist) {
			log.Printf("读数据文件失败: %v", err)
		}
		return data
	}
	if err := json.Unmarshal(raw, &data); err != nil {
		log.Printf("解析数据文件失败(用默认值): %v", err)
		return defaultData()
	}
	if data.State == nil {
		data.State = State{}
	}
	return data
}

func (s *Store) save(data Data) error {
	if err := os.MkdirAll(filepath.Dir(s.path), 0o755); err != nil {
		return err
	}
	raw, err := json.MarshalIndent(data, "", "  ")
	if err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(s.path), ".data-*.json")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	if _, err := tmp.Write(raw); err != nil {
		tmp.Close()
		os.Remove(tmpName)
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		os.Remove(tmpName)
		return err
	}
	if err := tmp.Close(); err != nil {
		os.Remove(tmpName)
		return err
	}
	return os.Rename(tmpName, s.path)
}

func (s *Store) snapshot() Data {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.load()
}

// patch 只带要改的字段, 没传的保持原样
func (s *Store) patch(patch map[string]string) (Data, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data := s.load()
	if v, ok := patch["session"]; ok {
		data.Config.Session = clamp(atoi(v, data.Config.Session), 1, 600)
	}
	if v, ok := patch["daily"]; ok {
		data.Config.Daily = clamp(atoi(v, data.Config.Daily), 0, 1440)
	}
	if v, ok := patch["cooldown"]; ok {
		data.Config.Cooldown = clamp(atoi(v, data.Config.Cooldown), 0, 1440)
	}
	if v, ok := patch["word"]; ok {
		word := strings.TrimSpace(v)
		runes := []rune(word)
		if len(runes) > 2 {
			runes = runes[:2]
		}
		data.Config.Word = string(runes)
	}
	if v, ok := patch["study_wait"]; ok {
		data.Config.StudyWait = clamp(atoi(v, data.Config.StudyWait), 0, 600)
	}
	if v, ok := patch["name"]; ok {
		name := strings.TrimSpace(v)
		if name != "" {
			runes := []rune(name)
			if len(runes) > 8 {
				runes = runes[:8]
			}
			data.Config.Name = string(runes)
		}
	}
	data.Version++
	if err := s.save(data); err != nil {
		return data, err
	}
	return data, nil
}

func (s *Store) setState(state State) (Data, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data := s.load()
	clean := State{}
	for key, value := range state {
		if len(clean) >= 32 {
			break
		}
		if key == "" || len(key) > 40 || len(value) > 200 {
			continue
		}
		clean[key] = value
	}
	data.State = clean
	data.StateUpdated = time.Now().Unix()
	if err := s.save(data); err != nil {
		return data, err
	}
	return data, nil
}

func atoi(value string, fallback int) int {
	n, err := strconv.Atoi(strings.TrimSpace(value))
	if err != nil {
		return fallback
	}
	return n
}

func clamp(value, low, high int) int {
	if value < low {
		return low
	}
	if value > high {
		return high
	}
	return value
}

// Server 把令牌和存储绑在一起
type Server struct {
	adminToken  string
	deviceToken string
	store       *Store
	/** 造句 + 语音合成（凭据在服务端，结果按字缓存） */
	voice *voiceStore
}

func (s *Server) authorize(r *http.Request, token string) bool {
	token = s.effectiveToken(r, token)
	if token == "" {
		return false
	}
	return token == s.adminToken || token == s.deviceToken
}

// token 可以在 ?token= 里, 也可以在 X-TvGuard-Token 头里(手机/电视都支持)
func (s *Server) effectiveToken(r *http.Request, token string) string {
	if token != "" {
		return token
	}
	return r.Header.Get("X-TvGuard-Token")
}

func wantsText(r *http.Request) bool {
	return r.URL.Query().Get("format") == "text"
}

func writeText(w http.ResponseWriter, lines []string) {
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	io.WriteString(w, strings.Join(lines, "\n")+"\n")
}

func writeJSON(w http.ResponseWriter, code int, body any) {
	raw, _ := json.Marshal(body)
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(code)
	w.Write(raw)
}

func (s *Server) fail(w http.ResponseWriter, r *http.Request, code int, message string) {
	if wantsText(r) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		w.WriteHeader(code)
		io.WriteString(w, "ok=0\nerror="+message+"\n")
		return
	}
	writeJSON(w, code, map[string]any{"ok": false, "error": message})
}

func configLines(data Data) []string {
	today := todayStr(time.Now())
	word, _ := effectiveWord(&data, today)
	lines := []string{
		"ok=1",
		fmt.Sprintf("version=%d", data.Version),
		"name=" + data.Config.Name,
		fmt.Sprintf("session=%d", data.Config.Session),
		fmt.Sprintf("daily=%d", data.Config.Daily),
		fmt.Sprintf("cooldown=%d", data.Config.Cooldown),
		"word=" + word,
		"study_date=" + today,
		fmt.Sprintf("study_wait=%d", data.Config.StudyWait),
	}
	return append(lines, rotationLines(data)...)
}

func stateLines(data Data) []string {
	lines := []string{
		"ok=1",
		fmt.Sprintf("version=%d", data.Version),
		fmt.Sprintf("state_updated=%d", data.StateUpdated),
	}
	for key, value := range data.State {
		lines = append(lines, key+"="+value)
	}
	// 字库锚点跟着状态回执一起下发: 电视每分钟都会上报一次状态, 所以换字库/
	// 调进度之后最多一分钟它就拿到了, 不用等 Version 变化那次拉取。
	return append(lines, rotationLines(data)...)
}

// rotationLines 是"字库轮换"的全套参数: 整库 + 起始日期 + 起始下标。
//
// 电视靠它自己算出"任意一天"该是哪个字 —— 电视关了一夜没同步时, 也能直接
// 摆对今天的字, 不会先摆一个别处算出来的字、等下一次同步回来再改
// (2026-09-14 早上实测: 开机先显示"午", 一分钟后变成服务端的"一")。
func rotationLines(data Data) []string {
	if len(data.Words) == 0 || data.WordStart == "" {
		return nil
	}
	return []string{
		"word_start=" + data.WordStart,
		fmt.Sprintf("word_offset=%d", data.WordOffset),
		"words=" + strings.Join(data.Words, ""),
	}
}

// readPatch 接受 JSON 或 k=v&k=v, 也接受直接写在 query 里
func readPatch(r *http.Request) map[string]string {
	patch := map[string]string{}
	body, err := io.ReadAll(io.LimitReader(r.Body, 8192))
	if err == nil && len(body) > 0 {
		text := strings.TrimSpace(string(body))
		if strings.HasPrefix(text, "{") {
			var raw map[string]any
			if json.Unmarshal(body, &raw) == nil {
				for key, value := range raw {
					patch[key] = fmt.Sprint(value)
				}
			}
		} else {
			for _, pair := range strings.Split(text, "&") {
				if idx := strings.Index(pair, "="); idx > 0 {
					patch[unescape(pair[:idx])] = unescape(pair[idx+1:])
				}
			}
		}
	}
	for key, values := range r.URL.Query() {
		if key == "token" || key == "format" || len(values) == 0 {
			continue
		}
		if _, exists := patch[key]; !exists {
			patch[key] = values[0]
		}
	}
	return patch
}

// unescape 解 application/x-www-form-urlencoded 的转义(+ 也当空格)。
//
// 两端 App 的 POST body 都是这种编码, 不解的话电视上报的汉字会以
// %E5%A4%96 的样子存进 data.json, 手机端就会看到一串百分号。
// 转义非法时原样返回, 不让一个坏字段把整次请求打回。
func unescape(value string) string {
	if decoded, err := url.QueryUnescape(value); err == nil {
		return decoded
	}
	return value
}

func (s *Server) handleConfig(w http.ResponseWriter, r *http.Request) {
	token := r.URL.Query().Get("token")
	if !s.authorize(r, token) {
		s.fail(w, r, http.StatusForbidden, "token")
		return
	}
	switch r.Method {
	case http.MethodGet:
		// 先翻篇: 跨天换字/手动指定过期都在这里处理, 字变了版本号会自增
		data := s.store.rollover()
		// 顺手把今天这个字的例句预热掉：大模型要 3~8 秒，等客户端来问时才现算就会超时
		// （手机上就踩到了：字读到了、句子没读）。这里每次拉配置都试一下，
		// sentence() 命中缓存就直接返回，只有第一次真去调大模型。
		if word, _ := effectiveWord(&data, todayStr(time.Now())); word != "" {
			go func(w string) {
				_, _ = s.voice.sentence(w)
			}(word)
		}
		if wantsText(r) {
			writeText(w, configLines(data))
			return
		}
		word, source := effectiveWord(&data, todayStr(time.Now()))
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "version": data.Version, "config": data.Config,
			"today_word": word, "today_source": source,
		})
	case http.MethodPost:
		if s.effectiveToken(r, token) != s.adminToken {
			s.fail(w, r, http.StatusForbidden, "token") // 只有家长能改
			return
		}
		data, err := s.store.patch(readPatch(r))
		if err != nil {
			s.fail(w, r, http.StatusInternalServerError, "save_failed")
			return
		}
		log.Printf("配置已更新(version=%d): %+v", data.Version, data.Config)
		if wantsText(r) {
			writeText(w, configLines(data))
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "version": data.Version, "config": data.Config,
		})
	default:
		s.fail(w, r, http.StatusMethodNotAllowed, "method")
	}
}

func (s *Server) handleState(w http.ResponseWriter, r *http.Request) {
	token := r.URL.Query().Get("token")
	if !s.authorize(r, token) {
		s.fail(w, r, http.StatusForbidden, "token")
		return
	}
	switch r.Method {
	case http.MethodPost:
		patch := readPatch(r)
		state := State{}
		for key, value := range patch {
			state[key] = value
		}
		data, err := s.store.setState(state)
		if err != nil {
			s.fail(w, r, http.StatusInternalServerError, "save_failed")
			return
		}
		if wantsText(r) {
			lines := []string{"ok=1", fmt.Sprintf("state_updated=%d", data.StateUpdated)}
			writeText(w, append(lines, rotationLines(data)...))
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "state_updated": data.StateUpdated,
		})
	case http.MethodGet:
		data := s.store.snapshot()
		if wantsText(r) {
			writeText(w, stateLines(data))
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "version": data.Version,
			"state_updated": data.StateUpdated, "state": data.State,
		})
	default:
		s.fail(w, r, http.StatusMethodNotAllowed, "method")
	}
}

func main() {
	port := os.Getenv("TVGUARD_PORT")
	if port == "" {
		port = "8080"
	}
	bind := os.Getenv("TVGUARD_BIND")
	if bind == "" {
		bind = "0.0.0.0"
	}
	dataPath := os.Getenv("TVGUARD_DATA")
	if dataPath == "" {
		dataPath = "/var/lib/tvguard/data.json"
	}
	server := &Server{
		adminToken:  os.Getenv("TVGUARD_ADMIN_TOKEN"),
		deviceToken: os.Getenv("TVGUARD_DEVICE_TOKEN"),
		store:       &Store{path: dataPath},
		voice:       newVoiceStore(dataPath),
	}
	if server.adminToken == "" || server.deviceToken == "" {
		log.Fatal("必须设置 TVGUARD_ADMIN_TOKEN 和 TVGUARD_DEVICE_TOKEN")
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "service": "tvguard", "time": time.Now().Unix(),
		})
	})
	mux.HandleFunc("/api/config", server.handleConfig)
	mux.HandleFunc("/api/state", server.handleState)
	mux.HandleFunc("/api/words", server.handleWords)
	mux.HandleFunc("/api/word_shift", server.handleWordShift)
	// 认字页的造句与读音（凭据只在服务端，结果按字缓存）
	mux.HandleFunc("/api/sentence", server.handleSentence)
	mux.HandleFunc("/api/voice", server.handleVoice)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			server.fail(w, r, http.StatusNotFound, "path")
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		io.WriteString(w, adminPage)
	})

	// 访问日志: 只记 方法 + 路径 + 来源 IP —— 绝不记 query(里面有 token)
	logged := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// 走 nginx 时 RemoteAddr 是 127.0.0.1, 真实客户端在 X-Forwarded-For 里
		host := ""
		if forwarded := r.Header.Get("X-Forwarded-For"); forwarded != "" {
			host = strings.TrimSpace(strings.Split(forwarded, ",")[0])
		}
		if host == "" {
			host, _, _ = net.SplitHostPort(r.RemoteAddr)
		}
		log.Printf("%s %s from %s", r.Method, r.URL.Path, host)
		mux.ServeHTTP(w, r)
	})

	httpServer := &http.Server{
		Addr:              bind + ":" + port,
		Handler:           logged,
		ReadHeaderTimeout: 10 * time.Second,
	}

	go func() {
		log.Printf("tvguard 云端配置服务已启动: http://%s  (数据: %s)", httpServer.Addr, dataPath)
		if err := httpServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Fatalf("启动失败: %v", err)
		}
	}()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	<-stop
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	httpServer.Shutdown(ctx)
	log.Print("已退出")
}

// 字库轮换: 家长导入一串字(由简到难), 服务端每天按顺序取一个发给电视。
//
// 设计要点:
//   - "今天的字"由服务端时钟决定, 电视只负责显示 —— 电视自己的时钟不准
//     (时区/断电丢时间) 都不会再让字卡住或重复;
//   - Config.Word 是"手动指定今天的字", 只保留当天, 跨天自动失效回到轮换
//     (不然家长忘了清, 字就永远卡住了 —— 这个坑实际踩过);
//   - 字变了必须自增 Version, 电视靠版本号才知道要来取新配置。
package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// 内置默认字库: 幼儿园大班 → 部编版一年级, 由简到难。
// 顺序即学习顺序, 家长随时在管理页整库替换; 重复字在清理时去掉。
const defaultWordsRaw = "" +
	// 幼儿园大班最基础的常见字
	"一二三四五六七八九十百千万" +
	"人口手足目耳鼻头心牙舌力毛皮" +
	"爸妈爷奶哥姐弟妹儿女子父母家" +
	"日月水火山石田土天云风雨雪电" +
	"上下左右前后里外中大小多少高" +
	"长短远近早晚白黑红黄蓝绿灰紫" +
	"猫狗鸟鱼虫马牛羊鸡鸭兔象虎熊" +
	"走跑跳飞看听说读写画玩吃喝睡" +
	"起坐站拿放开去回问答学习" +
	"书包本笔纸门窗户桌椅床衣帽鞋" +
	"车船机路桥树花草叶果米饭菜汤" +
	"好是不我你他有在和都能" +
	"星光沙河海春夏秋冬东南西北" +
	"午今明昨年月时分秒点半" +
	// 幼小衔接 / 一年级上册
	"天地人站对秋气了树叶片飞会个小船两头在里看见闪星江南可采莲鱼" +
	"尖尖蛙青清晴眼睛保护害事情请让病相遇喜欢怕言互令动万纯净阴" +
	"雷电阵冰冻霜吹落降游池入姓什双国王方玩很当音着急思床前光疑" +
	"低故乡色真高兴贝壳娃逗城阿戴眼镜它穿红服短时桥群竹牙用几步" +
	"乌鸦喝渴处找办旁许法放进数发朋友们礼貌谢" +
	// 一年级下册 / 生活扩展
	"睡醒脸刷梳洗早饭慢迟记作业尺橡皮文具盒问候让座借还对不起没关" +
	"系球拍踢跑道锻炼汗流梯危险注意安全红绿灯警察帮垃圾类桶扔保环" +
	"净随捡公物爱护照搬扛推收晒稻麦棉油盐糖酱醋苦辣酸甜锅碗瓢盆筷" +
	"做梦轰雾蒙露珠滚荷香成熟丰收喜洋洋鞭炮灯笼对联龙狮拜红包饺汤" +
	"圆端午饼赏菊登糕钟表零钱购物超市场医院挂号药感冒发烧咳嗽银行" +
	"邮车站机场地铁公交出租骑自行滑板"

const maxWords = 1500

const dateFmt = "2006-01-02"

var errBadWords = errors.New("字库不能为空")

var defaultWords = cleanWords(defaultWordsRaw)

// cleanWords 提取字符串里的汉字(其它字符全当分隔符), 去重保序。
func cleanWords(raw string) []string {
	seen := map[rune]bool{}
	words := []string{}
	for _, r := range raw {
		if r < 0x4e00 || r > 0x9fff || seen[r] {
			continue
		}
		seen[r] = true
		words = append(words, string(r))
	}
	return words
}

func todayStr(now time.Time) string {
	return now.Format(dateFmt)
}

// libraryIndex 轮换下标: 从 WordStart 那天起每天前进一格(可正可负)。
func libraryIndex(data *Data, today string) int {
	n := len(data.Words)
	if n == 0 {
		return -1
	}
	day, err := time.ParseInLocation(dateFmt, today, time.Local)
	if err != nil {
		return data.WordOffset % n
	}
	start, err := time.ParseInLocation(dateFmt, data.WordStart, time.Local)
	if err != nil {
		return data.WordOffset % n
	}
	idx := data.WordOffset + int(day.Sub(start).Hours()/24)
	return ((idx % n) + n) % n
}

// effectiveWord 今天该给电视哪个字: 手动指定优先, 否则字库轮换。
// source: manual / library / none(字库为空)。
func effectiveWord(data *Data, today string) (string, string) {
	if data.Config.Word != "" {
		return data.Config.Word, "manual"
	}
	if len(data.Words) == 0 {
		return "", "none"
	}
	return data.Words[libraryIndex(data, today)], "library"
}

// rollover 每次读配置前调用: 日期变了就翻篇(手动指定当天过期),
// 字变了就自增 Version 让电视来取。只在真正有变化时写盘。
func (s *Store) rollover() Data {
	s.mu.Lock()
	defer s.mu.Unlock()
	data := s.load()
	today := todayStr(time.Now())
	dirty := false
	if data.CurrentDate != today {
		// 手动指定只保当天; 首次迁移(CurrentDate 为空)时没有旧指定可清
		if data.CurrentDate != "" && data.Config.Word != "" {
			data.Config.Word = ""
			dirty = true
		}
		data.CurrentDate = today
		dirty = true
	}
	if len(data.Words) == 0 {
		data.Words = defaultWords
		dirty = true
	}
	if data.WordStart == "" {
		// 旧数据迁移: 字库刚种下时把轮换起点钉在当天, 否则下一天找不到
		// 起点会退回下标 0, 字就永远卡住不动
		data.WordStart = today
		dirty = true
	}
	word, _ := effectiveWord(&data, today)
	if word != data.ServedWord {
		data.ServedWord = word
		data.Version++
		dirty = true
	}
	if dirty {
		if err := s.save(data); err != nil {
			log.Printf("保存数据文件失败: %v", err)
		}
	}
	return data
}

// setWords 整库替换(管理页导入), 进度从头开始。
func (s *Store) setWords(raw string, resetToDefault bool) (Data, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data := s.load()
	if resetToDefault {
		data.Words = defaultWords
	} else {
		data.Words = cleanWords(raw)
	}
	if len(data.Words) == 0 {
		return data, errBadWords
	}
	if len(data.Words) > maxWords {
		data.Words = data.Words[:maxWords]
	}
	today := todayStr(time.Now())
	data.WordStart = today
	data.WordOffset = 0
	data.Config.Word = "" // 新字库生效, 手动指定作废
	word, _ := effectiveWord(&data, today)
	data.ServedWord = word
	data.Version++
	if err := s.save(data); err != nil {
		return data, err
	}
	return data, nil
}

// shiftWord 进度整体前进/后退 N 天(管理页"上一个字/下一个字")。
func (s *Store) shiftWord(delta int) (Data, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data := s.load()
	if len(data.Words) == 0 {
		data.Words = defaultWords
	}
	start, err := time.ParseInLocation(dateFmt, data.WordStart, time.Local)
	if err != nil {
		start = time.Now()
	}
	data.WordStart = start.AddDate(0, 0, -delta).Format(dateFmt)
	today := todayStr(time.Now())
	word, _ := effectiveWord(&data, today)
	data.ServedWord = word
	data.Version++
	if err := s.save(data); err != nil {
		return data, err
	}
	return data, nil
}

// ---- HTTP 接口 ------------------------------------------------------------

func (s *Server) handleWords(w http.ResponseWriter, r *http.Request) {
	token := r.URL.Query().Get("token")
	if s.effectiveToken(r, token) != s.adminToken || s.adminToken == "" {
		s.fail(w, r, http.StatusForbidden, "token")
		return
	}
	switch r.Method {
	case http.MethodGet:
		// rollover 而不是 snapshot: 管理页打开时也把日期翻篇, 看到的
		// 进度和电视拉配置时一致
		data := s.store.rollover()
		today := todayStr(time.Now())
		word, source := effectiveWord(&data, today)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "words": data.Words, "count": len(data.Words),
			"word_start": data.WordStart, "word_offset": data.WordOffset,
			"today_index": libraryIndex(&data, today), "today_word": word,
			"today_source": source,
		})
	case http.MethodPost:
		reset := r.URL.Query().Get("default") == "1"
		body, _ := io.ReadAll(io.LimitReader(r.Body, 256*1024))
		data, err := s.store.setWords(readWordsPayload(string(body)), reset)
		if err != nil {
			s.fail(w, r, http.StatusBadRequest, "words_empty")
			return
		}
		today := todayStr(time.Now())
		word, _ := effectiveWord(&data, today)
		log.Printf("字库已更新(%d 字), 今天的字: %s", len(data.Words), word)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok": true, "count": len(data.Words), "today_word": word,
			"today_index": libraryIndex(&data, today),
		})
	default:
		s.fail(w, r, http.StatusMethodNotAllowed, "method")
	}
}

func (s *Server) handleWordShift(w http.ResponseWriter, r *http.Request) {
	token := r.URL.Query().Get("token")
	if s.effectiveToken(r, token) != s.adminToken || s.adminToken == "" {
		s.fail(w, r, http.StatusForbidden, "token")
		return
	}
	if r.Method != http.MethodPost {
		s.fail(w, r, http.StatusMethodNotAllowed, "method")
		return
	}
	delta, err := strconv.Atoi(strings.TrimSpace(r.URL.Query().Get("delta")))
	if err != nil || delta == 0 {
		delta = 1
	}
	delta = clamp(delta, -30, 30)
	data, err := s.store.shiftWord(delta)
	if err != nil {
		s.fail(w, r, http.StatusInternalServerError, "save_failed")
		return
	}
	today := todayStr(time.Now())
	word, _ := effectiveWord(&data, today)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok": true, "today_word": word, "today_index": libraryIndex(&data, today),
	})
}

// readWordsPayload 兼容 JSON {"words": "..."} 和纯文本(逐字提取)。
func readWordsPayload(body string) string {
	text := strings.TrimSpace(body)
	if strings.HasPrefix(text, "{") {
		var raw map[string]any
		if json.Unmarshal([]byte(text), &raw) == nil {
			switch v := raw["words"].(type) {
			case string:
				return v
			case []any:
				parts := make([]string, 0, len(v))
				for _, item := range v {
					parts = append(parts, strings.TrimSpace(fmt.Sprint(item)))
				}
				return strings.Join(parts, "")
			}
		}
	}
	return text
}

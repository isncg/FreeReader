package com.freereader.android.core.text;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TXT/HTML 的编码检测（纯 Java）。
 * 顺序：BOM → <meta charset>/XML 声明 → 严格 UTF-8 校验 → GB18030/Big5/Shift_JIS/EUC-KR 打分。
 * 注意：android.icu.text.CharsetDetector 不在 SDK 公开存根里，不能引用。
 */
public final class EncodingDetect {

    public static final class Result {
        public final String charset;
        public final int bomLen;

        public Result(String charset, int bomLen) {
            this.charset = charset;
            this.bomLen = bomLen;
        }

        @Override
        public String toString() {
            return charset + (bomLen > 0 ? " (bom " + bomLen + ")" : "");
        }
    }

    private static final Pattern META_CHARSET = Pattern.compile(
            "charset\\s*=\\s*[\"']?\\s*([a-zA-Z0-9_\\-]{2,20})");

    // 简体/繁体高频字（用于打分，不求全）
    private static final String COMMON_SC =
            "的一是不了在人有我他这个们中来上大为和国地到以说时要就出会可也你对生能而子那得于着下自之年过发后作里用道行所然家种事成方多经么去法学如都同现当没动面起看定天分还进好小部其些主样理心她本前开但因只从想实日军者意无力它与长把机十民第公此已工使情明性知全三又关点正业外将两高间由问很最重并物手应战向头文体政美相见被利什二等产或新己制身果加西斯月话合回特代内信表化老给世位次度门任常先海通教儿原东声提立及比员解水名真论处走义各入几口认条平系气题活尔更别打女变四神总何电数安少报才结反受目太量再感建务做接必场件计管期市直德资命山金指克许统区保至队形社便空决治展马科司五基眼书非则听白却界达光放强即像难且权思王象完设式色路记南品住告类求据程北边死张该交规万取拉格望觉术领共确传师观清今切院让识候带导争运笑飞风步改收根干造言联持组每济车亲极林服快办议往元英士证近失转夫令准布始怎呢存未远叫台单影具罗字爱击流备兵连调深商算质团集百需价花党华城石级整府离况亚请技际约示复病息究线似官火断精满支视消越器容照须九增研写称企八功吗包片史委乎查轻易早曾除农找装广显吧阿李标谈吃图念六引历首医局突专费号尽另周较注语仅考落青随选列武红响虽推势参希古众构房半节土投某案黑维革划敌致陈律足态护七兴派孩验责营星够章音跟志底站严巴例防族供效续施留讲型料终答紧黄绝奇察母京段依批群项故按河米围江织害斗双境客纪采举杀攻父苏密低朝友诉止细愿千值仍男钱破网热助倒育属坐帝限船脸职速刻乐否刚威毛状率甚独球般普怕弹校苦创假久错承印晚兰试股拿脑预谁益阳若哪微尼继送急血惊伤素药适波夜省初喜卫源食险待述陆习置居劳财环排福纳欢雷警获模充负云停木游龙树疑层冷洲冲射略范竟句室异激汉村哈策演简卡罪判担州静退既衣您宗积余痛检差富灵协角占配征修皮挥胜降阶审沉坚善妈刘读啊超免压银买皇养伊怀执副乱抗犯追帮宣佛岁航优怪香著田铁控税左右份穿艺背阵草脚概恶块顿敢守酒岛托央户烈洋哥索胡款靠评版宝座释景顾弟登货互付伯慢欧换闻危忙核暗姐介坏讨丽良序升监临亮露永呼味野架域沙掉括舰鱼杂误湾吉减编楚肯测败屋跑梦散温困剑渐封救贵枪缺楼县尚毫移娘朋画班智亦耳恩短掌恐遗固席松秘谢鲁遇康虑幸均销钟诗藏赶剧票损忽巨炮旧端探湖录叶春乡附吸予礼港雨呀板庭妇归睛饭额含顺输摇招婚脱补谓督毒油疗旅泽材灭逐莫笔亡鲜词圣择寻厂睡博勒烟授诺伦岸奥唐卖俄炸载洛健堂旁宫喝借君禁阴园谋避抓荣姑孙逃牙束跳顶玉镇雪午练迫爷篇肉嘴馆遍凡础洞卷坦牛宁纸诸训私庄祖丝翻暴森塔默握戏隐熟骨访弱蒙歌店鬼软典欲萨伙遭盘爸扩盖弄雄稳忘亿刺拥徒姆杨齐赛趣曲刀床迎冰虚玩析窗醒妻透购替塞努休虎扬途侵刑绿兄迅套贸毕唯谷轮库迹尤竞街促延震弃甲伟麻川申缓潜闪售灯针哲络抵朱埃抱鼓植纯夏忍页杰筑折郑贝尊吴秀混臣雅振染盛怒舞圆搞狂措姓残秋培迷诚宽宇猛摆梅毁伸摩盟末乃悲拍丁赵硬麦蒋操耶阻订彩抽赞魔纷沿喊违妹浪汇币丰蓝殊献桌啦瓦莱援译夺汽烧距裁偏符勇触课敬哭懂墙召罚侠厅拜巧侧冒债融惯享戴童犹乘挂奖绍厚纵障讯涉彻刊丈爆乌役描洗玛患妙镜唱烦签仙彼弗症仿倾牌陷鸟轰咱菜闭奋庆撤泪茶疾缘播朗杜奶季丹狗尾仪偷奔珠虫驻孔宜艾桥淡翼恨繁寒伴";

    private static final String COMMON_TRAD =
            "的一是不了在人有我他這個們說時要會就出可也你對生能而子那得於著下自之年過發後作裡用道行所然家種事成方多經麼去法學如都同現當沒動面起看定天分還進好小部其些主樣理心她本前開但因只從想實日軍者意無力它與長把機十民第公此已工使情明性知全三又關點正業外將兩高間由問很最重並物手應戰向頭文體政美相見被利什二等產或新己制身果加西斯月話合回特代內信表化老給世位次度門任常先海通教兒原東聲提立及比員解水名真論處走義各入幾口認條平系氣題活爾更別打女變四神總何電數安少報才結反受目太量再感建務做接必場件計管期市直德資命山金指克許統區保至隊形社便空決治展馬科司五基眼書非則聽白卻界達光放強即像難且權思王象完設式色路記南品住告類求據程北邊死張該交規萬取拉格望覺術領共確傳師觀清今切院讓識候帶導爭運笑飛風步改收根乾造言聯持組每濟車親極林服快辦議往元英士證近失轉夫令準布始怎呢存未遠叫台單影具羅字愛擊流備兵連調深商算質團集百需價花黨華城石級整府離況亞請技際約示復病息究線似官火斷精滿支視消越器容照須九增研寫稱企八功嗎包片史委乎查輕易早曾除農找裝廣顯吧阿李標談吃圖念六引歷首醫局突專費號盡另周較注語僅考落青隨選列武紅響雖推勢參希古眾構房半節土投某案黑維革劃敵致陳律足態護七興派孩驗責營星夠章音跟志底站嚴巴例防族供效續施留講型料終答緊黃絕奇察母京段依批群項故按河米圍江織害鬥雙境客紀採舉殺攻父蘇密低朝友訴止細願千值仍男錢破網熱助倒育屬坐帝限船臉職速刻樂否剛威毛狀率甚獨球般普怕彈校苦創假久錯承印晚蘭試股拿腦預誰益陽若哪微尼繼送急血驚傷素藥適波夜省初喜衛源食險待述陸習置居勞財環排福納歡雷警獲模充負雲停木遊龍樹疑層冷洲衝射略範竟句室異激漢村哈策演簡卡罪判擔州靜退既衣您宗積餘痛檢差富靈協角佔配徵修皮揮勝降階審沉堅善媽劉讀啊超免壓銀買皇養伊懷執副亂抗犯追幫宣佛歲航優怪香田鐵控稅左右份穿藝背陣草腳概惡塊頓敢守酒島托央戶烈洋哥索胡款靠評版寶座釋景顧弟登貨互付伯慢歐換聞危忙核暗姐介壞討麗良序升監臨亮露永呼味野架域沙掉括艦魚雜誤灣吉減編楚肯測敗屋跑夢散溫困劍漸封救貴槍缺樓縣尚毫移娘朋畫班智亦耳恩短掌恐遺固席松秘謝魯遇康慮幸均銷鐘詩藏趕劇票損忽巨炮舊端探湖錄葉春鄉附吸予禮港雨呀板庭婦歸睛飯額含順輸搖招婚脫補謂督毒油療旅澤材滅逐莫筆亡鮮詞聖擇尋廠睡博勒煙授諾倫岸奧唐賣俄炸載洛健堂旁宮喝借君禁陰園謀避抓榮姑孫逃牙束跳頂玉鎮雪午練迫爺篇肉嘴館遍凡礎洞卷坦牛寧紙諸訓私莊祖絲翻暴森塔默握戲隱熟骨訪弱蒙歌店鬼軟典欲薩伙遭盤爸擴蓋弄雄穩忘億刺擁徒姆楊齊賽趣曲刀床迎冰虛玩析窗醒妻透購替塞努休虎揚途侵刑綠兄迅套貿畢唯谷輪庫跡尤競街促延震棄甲偉麻川申緩潛閃售燈針哲絡抵朱埃抱鼓植純夏忍頁傑築折鄭貝尊吳秀混臣雅振染盛怒舞圓搞狂措姓殘秋培迷誠寬宇猛擺梅毀伸摩盟末乃悲拍丁趙硬麥蔣操耶阻訂彩抽贊魔紛沿喊違妹浪匯幣豐藍殊獻桌啦瓦萊援譯奪汽燒距裁偏符勇觸課敬哭懂牆召罰俠廳拜巧側冒債融慣享戴童猶乘掛獎紹厚縱障訊涉徹刊丈爆烏役描洗瑪患妙鏡唱煩簽仙彼弗症仿傾牌陷鳥轟咱菜閉奮慶撤淚茶疾緣播朗杜奶季丹狗尾儀偷奔珠蟲駐孔宜艾橋淡翼恨繁寒伴";

    private EncodingDetect() {
    }

    public static Result detect(byte[] data) {
        int n = data.length;
        // 1) BOM
        if (n >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
            return new Result("UTF-8", 3);
        }
        if (n >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            return new Result("UTF-16LE", 2);
        }
        if (n >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            return new Result("UTF-16BE", 2);
        }
        // 2) <meta charset> / XML 声明（只看头部 ASCII 区域）
        String head = new String(data, 0, Math.min(n, 4096), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        Matcher m = META_CHARSET.matcher(head);
        if (m.find()) {
            String cs = canonical(m.group(1));
            if (cs != null && Charset.isSupported(cs)) return new Result(cs, 0);
        }
        // 3) 严格 UTF-8
        if (isValidUtf8(data)) return new Result("UTF-8", 0);
        // 4) 候选打分
        String[] candidates = {"GB18030", "Big5", "Shift_JIS", "EUC-KR"};
        String best = "GB18030";
        double bestScore = Double.NEGATIVE_INFINITY;
        int sampleLen = Math.min(n, 64 * 1024);
        for (String csName : candidates) {
            if (!Charset.isSupported(csName)) continue;
            double sc = score(data, sampleLen, csName);
            if (sc > bestScore) {
                bestScore = sc;
                best = csName;
            }
        }
        return new Result(best, 0);
    }

    public static String decode(byte[] data, Result r) {
        Charset cs = Charset.forName(r.charset);
        CharsetDecoder dec = cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try {
            return dec.decode(ByteBuffer.wrap(data, r.bomLen, data.length - r.bomLen)).toString();
        } catch (CharacterCodingException e) {
            // REPLACE 策略下不应发生；兜底按默认字符集解
            return new String(data, r.bomLen, data.length - r.bomLen);
        }
    }

    public static String decodeText(byte[] data) {
        return decode(data, detect(data));
    }

    private static String canonical(String name) {
        String s = name.trim().toLowerCase(Locale.ROOT);
        switch (s) {
            case "utf8":
            case "utf-8":
                return "UTF-8";
            case "gb2312":
            case "gbk":
            case "gb18030":
            case "x-gbk":
            case "cp936":
                return "GB18030";
            case "big5":
            case "big5-hkscs":
            case "cp950":
                return "Big5";
            case "utf-16":
            case "utf16":
            case "utf-16le":
                return "UTF-16LE";
            case "utf-16be":
                return "UTF-16BE";
            case "shift_jis":
            case "shift-jis":
            case "sjis":
            case "ms932":
            case "windows-31j":
                return "Shift_JIS";
            case "euc-kr":
            case "euckr":
            case "cp949":
                return "EUC-KR";
            case "euc-jp":
                return "EUC-JP";
            case "iso-8859-1":
            case "latin1":
            case "windows-1252":
                return "ISO-8859-1";
            default:
                return s;
        }
    }

    private static boolean isValidUtf8(byte[] data) {
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            dec.decode(ByteBuffer.wrap(data));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static double score(byte[] data, int len, String charsetName) {
        String s;
        try {
            CharsetDecoder dec = Charset.forName(charsetName).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            s = dec.decode(ByteBuffer.wrap(data, 0, len)).toString();
        } catch (CharacterCodingException e) {
            return -1e9;
        }
        int total = 0, bad = 0, hits = 0, han = 0, kana = 0, hangul = 0, ascii = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') continue;
            total++;
            if (c == '\uFFFD') {
                bad++;
            } else if (c < 0x80) {
                ascii++;
            } else if (c >= 0x4E00 && c <= 0x9FFF) {
                han++;
                if (COMMON_SC.indexOf(c) >= 0 || COMMON_TRAD.indexOf(c) >= 0) hits++;
            } else if (c >= 0x3040 && c <= 0x30FF) {
                kana++;
                hits++;
            } else if (c >= 0xAC00 && c <= 0xD7A3) {
                hangul++;
                hits++;
            } else if (c >= 0x3000 && c <= 0x303F || c >= 0xFF00 && c <= 0xFFEF || c >= 0x2000 && c <= 0x206F) {
                hits++; // 中日韩标点/全角
            }
        }
        if (total == 0) return 0;
        double hitRate = hits / (double) total;
        double badRate = bad / (double) total;
        double sc = hitRate * 2.0 - badRate * 10.0;
        // 汉字/假名/谚文占比过低的候选（例如把 GBK 当韩文解出来）再扣分
        double cjk = (han + kana + hangul) / (double) total;
        if (cjk < 0.05 && (hits == 0)) sc -= 0.5;
        if (charsetName.equals("EUC-KR") && hangul == 0) sc -= 1.0;
        if (charsetName.equals("Shift_JIS") && kana == 0 && hangul == 0) sc -= 0.5;
        if (charsetName.equals("Big5") && han == 0) sc -= 1.0;
        if (charsetName.equals("GB18030") && han == 0) sc -= 1.0;
        return sc;
    }
}

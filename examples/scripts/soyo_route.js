var sceneShow = (function () {
    var sourceSha256 = "b3d43b43ca61f82e3de20f55240ec7a75f9e0ba9b4917eb950df0bf39fff8543";
    var locations = {
        sf01: { id: "loc_cafe", title: "咖啡店二层 / 午休 / 靠窗" },
        sf02: { id: "loc_oldroom", title: "旧练习室 / 黄昏 18:50" },
        sf03: { id: "loc_konbini", title: "便利店门口 / 夜 21:30" },
        sf04: { id: "loc_backstage", title: "live house 后台 / 夜 / 演出后" }
    };
    var shots = {
        sf01_sh01: ["two", false], sf01_sh02: ["anon", false], sf01_sh03: ["soyo", false],
        sf01_sh04: ["two", true], sf01_sh05: ["soyo", false], sf01_sh06: ["two", false],
        sf02_sh01: ["two", false], sf02_sh02: ["two", true], sf02_sh03: ["two", false],
        sf02_sh04: ["two", true], sf02_sh05: ["two", false],
        sf03_sh01: ["two", false], sf03_sh02: ["two", true], sf03_sh03: ["two", false],
        sf03_sh04: ["soyo", false], sf03_sh05: ["anon", false], sf03_sh06: ["two", false],
        sf04_sh01: ["two", false], sf04_sh02: ["soyo", false], sf04_sh03: ["anon", false],
        sf04_sh04: ["two", true], sf04_sh05: ["two", true], sf04_sh06: ["two", false]
    };
    var shotAtLine = {
        10: "sf01_sh01", 21: "sf01_sh02", 23: "sf01_sh03", 26: "sf01_sh04",
        27: "sf01_sh05", 33: "sf01_sh06", 60: "sf02_sh01", 61: "sf02_sh02",
        74: "sf02_sh04", 80: "sf02_sh05", 114: "sf03_sh01", 115: "sf03_sh02",
        117: "sf03_sh03", 130: "sf03_sh04", 134: "sf03_sh05", 141: "sf03_sh06",
        163: "sf04_sh01", 176: "sf04_sh02", 184: "sf04_sh03", 187: "sf04_sh04"
    };
    var rows = {
        sf01_b01: [
            [10, "n", "（咖啡店二层 ／ 午休 ／ 靠窗的位置）"],
            [12, "soyo", "爱音酱，坐这边。光从左边来，你气色会好一点。"],
            [13, "anon", "……你连打光都管。"],
            [15, "soyo", "温柔是分工，不是天赋。"]
        ],
        sf01_b02: [
            [16, "soyo", "我想请你帮个忙。宣传影片里，我希望我们两个……看起来最亲密。"],
            [17, "anon", "最亲密。这个形容词是能被安排的？"],
            [19, "soyo", "可以的哦。只要两个人都配合。"],
            [21, "anon", "为什么要我配合。"],
            [23, "soyo", "因为爱音酱也喜欢被人关注。我喜欢被人喜欢。我们各取所需，很干净的交易。"],
            [24, "anon", "……从你嘴里说出来，“交易”这个词都穿着制服。"],
            [25, "soyo", "呵呵。"]
        ],
        sf01_b03: [
            [26, "n", "（素世推过来一张手写清单：拍摄时段、站位、要抓拍的三个瞬间。精细到让人不安。）"]
        ],
        sf01_b04: [
            [27, "soyo", "还有一个请求。拍灯的时候……不要只拍她唱歌。拍她笑的时候。"],
            [29, "anon", "为什么。"],
            [31, "soyo", "……因为有人需要被证明，她在这里是幸福的。"],
            [33, "soyo", "开玩笑的。别用那种眼神看我。"]
        ],
        sf01_b05: [
            [36, "choice", "接受交易——但我也要知道你在交易什么"],
            [39, "soyo", "……贪心哦。"],
            [40, "soyo", "那好。我交易的，是“一个我不能被替代的位置”。"],
            [42, "anon_in", "她说出口的时候，反而轻松了。"]
        ],
        sf02_b01: [
            [60, "n", "（旧练习室 ／ 黄昏 18:50 ／ 无人的音乐教室）"],
            [61, "n", "（素世来取一样“很久以前留在这里的东西”——一只旧谱夹。她翻开第一页，指腹压住一个签名，停了三秒。）"]
        ],
        sf02_b02: [
            [64, "soyo", "……这里不能待太久。我们走吧。"],
            [66, "anon", "你刚才那个表情。"],
            [67, "soyo", "我没有表情。"],
            [68, "anon", "你有。就是那种——“温柔用完，还没充电”的表情。"],
            [70, "soyo", "（笑）爱音酱，观察力用错地方很可惜。"],
            [72, "anon", "那我教你怎么用在正确的地方。你把手抬起来盖住脸的时候，最不像你。"],
            [73, "anon", "那种姿势是“我在做决定，而且我已经决定了”。你不是温柔，你是在开会。"]
        ],
        sf02_b03: [
            [74, "n", "（空气断了。素世把谱夹合上，动作很轻，像怕它碎。）"],
            [76, "soyo", "……你知道吗。你这种自以为是的人，我见过很多次。"],
            [77, "soyo", "回国之后没地方去、又急着被夸的那种人，通常——"],
            [78, "anon", "通常什么。"]
        ],
        sf02_b04: [
            [80, "soyo", "……对不起。"],
            [81, "soyo", "对不起，爱音酱。我不该说那种话。今天到这里为止。"],
            [82, "n", "（她恢复得很快，快得残忍。白天的笑重新挂好，边角压平。）"],
            [85, "anon_in", "她道歉的语气，比刚才那句伤人的话更像真心。"],
            [86, "anon_in", "所以更可怕。"]
        ],
        sf02_b05: [
            [89, "choice", "“你说中了。我确实是那种人。所以你那句不是骂我，是认亲。”"],
            [91, "n", "（那只压平笑容的手，松开了。）"],
            [93, "soyo", "…………认亲。亏你想得出来。"],
            [94, "soyo", "但是，我收下了。这种话，一天只能听一次。"]
        ],
        sf03_b01: [
            [114, "n", "（便利店门口 ／ 夜 21:30 ／ 招牌的白光落在湿路上）"],
            [115, "n", "（爱音撞见素世手里拿着两杯热可可，站了很久，然后把其中一杯放回货架。）"]
        ],
        sf03_b02: [
            [117, "anon", "素世同学。你在演“我买多了”的独角戏吗。"],
            [119, "soyo", "……被看到了啊。真丢人。"],
            [121, "anon", "一杯是给自己的，另一杯是给“某个还会接的人”。"],
            [122, "soyo", "（很轻）……我以前，只要递出去，一定有人接。"],
            [123, "soyo", "现在我递出去，需要理由。理由是“因为我们关系好”。可是——"],
            [124, "soyo", "……“因为我们关系好”这句话，要由对方先说，才算数。"]
        ],
        sf03_b03: [
            [125, "anon", "所以你等了二十分钟。"],
            [127, "soyo", "我数了。我数东西很厉害。"],
            [129, "anon", "喂，那是我台词。"],
            [130, "n", "（素世终于露出一个不是“温柔”的笑。很小，很难看，很真。）"]
        ],
        sf03_b04: [
            [132, "soyo", "爱音酱，我很贪心哦。我要的不是一段影片，我要的是——所有人都不能没有我。"],
            [134, "anon", "知道了。"],
            [135, "soyo", "……你不觉得可怕吗。"],
            [137, "anon", "可怕。但我可是运营担当。"],
            [138, "anon", "被人需要是流量。主动麻烦别人，才是留存。"],
            [139, "anon", "所以我给你一个更长期的方案：你也可以来麻烦我。不用带礼物，不用穿制服，不用安排打光。"]
        ],
        sf03_b05: [
            [141, "soyo", "…………"],
            [142, "soyo", "那我先试一件小事。"],
            [144, "anon", "说。"],
            [146, "soyo", "……可可，你帮我喝掉一杯。我乳糖不耐，又不想浪费。"],
            [147, "anon", "这叫麻烦？"],
            [148, "soyo", "这叫开始。"]
        ],
        sf04_b01: [
            [163, "n", "（live house 后台 ／ 夜 ／ 演出后）"],
            [165, "soyo", "照片发出去了吗。"],
            [166, "anon", "发了。"],
            [168, "soyo", "站位是按清单的？"],
            [170, "anon", "不是。我把你那张“完美微笑”裁掉了，用了你搬音箱时皱眉的。"],
            [172, "soyo", "……为什么要用那种。"],
            [174, "anon", "因为评论区第一句是“长崎同学看起来好温柔”。第二句是“她看起来像真的在场”。"],
            [175, "anon", "第二句，是我最想拍到的。"]
        ],
        sf04_b02: [
            [176, "n", "（长久的沉默。）"],
            [178, "soyo", "爱音酱。"],
            [179, "soyo", "……我大概，会说出很不好听的话。"],
            [181, "anon", "熟人才配说那种话，我懂。"],
            [183, "soyo", "我很怕。怕有一天，乐队里没有人再需要我。到那时候，我大概连“温柔”都留不住。"],
            [184, "anon", "那就别留。"],
            [186, "anon", "剩下的那些，我这边收。我营业能力很强的。"]
        ],
        sf04_b03: [
            [187, "n", "（素世抬起手，做了一次那个手势——但这次不是挡住脸，是把手掌贴在爱音的手背上，慢慢放下来。）"],
            [189, "soyo", "……这个动作，是“最终决定”的意思。"],
            [190, "anon", "决定什么。"],
            [191, "soyo", "决定不安排你。"]
        ],
        sf04_b04: [
            [193, "n", "—— 素世线 END「仮面の下も」 ——"],
            [194, "system", "感谢游玩《迷子でも、一緒に》测试版。"]
        ]
    };
    var entryShot = {
        sf01_b01: "sf01_sh01", sf01_b02: "sf01_sh01", sf01_b03: "sf01_sh04",
        sf01_b04: "sf01_sh05", sf01_b05: "sf01_sh06", sf02_b01: "sf02_sh01",
        sf02_b02: "sf02_sh03", sf02_b03: "sf02_sh04", sf02_b04: "sf02_sh05",
        sf02_b05: "sf02_sh05", sf03_b01: "sf03_sh01", sf03_b02: "sf03_sh03",
        sf03_b03: "sf03_sh03", sf03_b04: "sf03_sh04", sf03_b05: "sf03_sh06",
        sf04_b01: "sf04_sh01", sf04_b02: "sf04_sh02", sf04_b03: "sf04_sh04",
        sf04_b04: "sf04_sh06"
    };
    var notes = {
        sf01_b01: "未演出：坐姿、落座和窗侧打光；演员在空排练台站立。",
        sf01_b03: "未演出：推纸和清单物件；桌面插入镜头改用双人中景观察。",
        sf01_b04: "未演出：认真与恢复笑的面部变化；本轮核对文字和观看对象。",
        sf02_b01: "未演出：持谱夹、翻页、指腹接触；三秒只作提示点计时。",
        sf02_b03: "未演出：轻合谱夹；该镜头只能核对素世与爱音的观看关系。",
        sf02_b04: "未演出：迅速恢复笑；内心文字不会给素世发送说话气泡。",
        sf02_b05: "未演出：手松开与害羞表情；保留原旁白。",
        sf03_b01: "未演出：两杯可可、放回货架、湿路和招牌；不改变实际物件。",
        sf03_b03: "未演出：真实小笑的表情资源。",
        sf04_b02: "未演出：恐惧的脸部表演；保留原停顿。",
        sf04_b03: "未演出：掌心贴手背和放低；双人中景替代手部镜头，计时不证明接触。"
    };

    function camera(p, id, record) {
        var shot = shots[id];
        p.camera();
        if (shot[0] === "two") {
            p.player.cameraFrame(p.x(0, 4.8), p.ground + 1.45, p.z(0, 4.8), p.actors, 0);
            p.player.cameraFov(48, 0);
        } else {
            var index = shot[0] === "soyo" ? 0 : 1;
            var forward = index === 0 ? -0.85 : 0.85;
            var facing = index === 0 ? 1 : -1;
            p.player.cameraTo(p.x(forward + facing * 1.7, 2.6), p.ground + 1.5,
                p.z(forward + facing * 1.7, 2.6), p.x(forward, 0), p.ground + 1.32, p.z(forward, 0), 0);
            p.player.cameraFov(42, 0);
        }
        p.player.cameraRoll(0, 0);
        p.player.cameraClip(false);
        if (record) p.trace("shot", { id: id, style: "rehearsal", mode: shot[0], simulated: shot[1] });
    }

    function pages(text) {
        var result = [];
        while (text.length > 54) {
            var end = 54;
            var code = text.charCodeAt(end - 1);
            if (code >= 0xD800 && code <= 0xDBFF) end--;
            result.push(text.substring(0, end));
            text = text.substring(end);
        }
        result.push(text);
        return result;
    }

    function message(channel, line, text) {
        if (channel === "soyo") return "素世：" + text;
        if (channel === "anon") return "爱音：" + text;
        if (channel === "anon_in") return "[内心·爱音] " + text;
        if (channel === "choice") return "[已选回应] " + text;
        if (channel === "system" || line === 193) return "[片尾] " + text;
        return "[旁白] " + text;
    }

    function makePart(id, lines) {
        var scene = id.substring(0, 4);
        var timeline = [];
        var cursor = 0;
        for (var i = 0; i < lines.length; i++) {
            var row = lines[i];
            var split = pages(row[2]);
            for (var page = 0; page < split.length; page++) {
                var ticks = Math.max(40, Math.ceil(split[page].length * 20 / 6));
                timeline.push({ at: cursor, row: row, text: split[page], page: page + 1, pages: split.length, ticks: ticks });
                cursor += ticks;
            }
            cursor += row[0] === 176 ? 26 : 6;
        }
        var tail = id === "sf03_b05" ? 30 : id === "sf04_b03" ? 40 : 10;
        return {
            duration: cursor + tail,
            play: function (p) {
                var location = locations[scene];
                if (!p.soyoScope) {
                    p.soyoScope = true;
                    p.trace("scope", { mode: "text-camera-rehearsal", sourceSha256: sourceSha256, choices: [36, 89],
                        limitations: ["no authored gestures or facial expressions", "no props or contact", "chat is not a subtitle track", "one rehearsal stage; no scenery or dissolve"] });
                }
                p.trace("block", { scene: scene, beat: id, location: location.id,
                    anchor: "director-relative rehearsal stage; no location or scenery change" });
                p.player.sendMessage("[段] " + id + " / " + location.title + "；同一排练台，未换实景。 ");
                if (notes[id]) p.player.sendMessage("[表演提示] " + notes[id]);
                function cue(at, cueId) {
                    p.after(at, function () { p.trace("cue", { id: cueId, rendered: false }); });
                }
                for (var j = 0; j < timeline.length; j++) (function (item) {
                    p.after(item.at, function () {
                        var line = item.row[0], channel = item.row[1];
                        if (item.page === 1 && shotAtLine[line]) camera(p, shotAtLine[line], true);
                        if (channel === "soyo" || channel === "anon") {
                            p.actors[channel === "soyo" ? 0 : 1].bubble(item.text, item.ticks);
                        }
                        var output = message(channel, line, item.text);
                        p.player.sendMessage(output);
                        p.trace("text", { sourceLine: line, channel: channel, text: item.text,
                            page: item.page, pages: item.pages, ticks: item.ticks, message: output });
                    });
                    p.after(item.at + item.ticks, function () {
                        p.trace("textEnd", { sourceLine: item.row[0], page: item.page });
                    });
                    if (item.page === 1 && item.row[0] === 61) {
                        cue(item.at, "signature_contact");
                        p.after(item.at + 60, function () {
                            p.trace("cue", { id: "signature_hold_end", rendered: false });
                            camera(p, "sf02_sh03", true);
                        });
                    }
                    if (item.page === 1 && item.row[0] === 187) {
                        p.after(item.at + 10, function () {
                            p.trace("cue", { id: "hand_approach", rendered: false });
                            camera(p, "sf04_sh05", true);
                        });
                        p.after(item.at + 40, function () {
                            p.trace("cue", { id: "hands_lowered", rendered: false });
                            camera(p, "sf04_sh06", true);
                        });
                    }
                }(timeline[j]));
            }
        };
    }

    var parts = {};
    for (var key in rows) parts[key] = makePart(key, rows[key]);
    return {
        id: "soyo_route",
        title: "素世线 · 文本与分镜排练",
        prefix: "[素世]",
        roles: [
            { label: "素世", names: ["长崎素世", "長崎そよ", "素世"] },
            { label: "爱音", names: ["千早爱音", "千早愛音"] }
        ],
        prepare: function (p, first) {
            if (!SCENE_ENTRY.rehearsal) throw new Error("本稿仅供文本与分镜排练，不能作为完整演出发布。");
            p.player.sendMessage("[范围] 文本与分镜排练：未演出坐姿、表情、道具和掌背接触；旁白／内心／片尾使用聊天，未实现实景换场或叠化。");
            p.player.sendMessage("[路线] 咖啡店：接受交易并追问；旧练习室：你说中了，是认亲。已选回应只显示文字，不当作新增角色对白。");
            p.place(-0.85, 0, 0.85, 0, 0);
            p.actors[0].stopMoving();
            p.actors[1].stopMoving();
            camera(p, entryShot[first], false);
        },
        parts: parts
    };
}());

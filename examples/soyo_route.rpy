
## 素世线 ######################################################################

label route_soyo:

    scene bg cafe
    show soyo happy at stage_left
    show anon normal at stage_right
    with dissolve
    n "（咖啡店二层 ／ 午休 ／ 靠窗的位置）"

    soyo "爱音酱，坐这边。光从左边来，你气色会好一点。"
    anon "……你连打光都管。"
    show soyo normal at stage_left
    soyo "温柔是分工，不是天赋。"
    soyo "我想请你帮个忙。宣传影片里，我希望我们两个……看起来最亲密。"
    anon "最亲密。这个形容词是能被安排的？"
    show soyo happy at stage_left
    soyo "可以的哦。只要两个人都配合。"
    show anon normal at stage_right
    anon "为什么要我配合。"
    show soyo normal at stage_left
    soyo "因为爱音酱也喜欢被人关注。我喜欢被人喜欢。我们各取所需，很干净的交易。"
    anon "……从你嘴里说出来，\u201c交易\u201d这个词都穿着制服。"
    soyo "呵呵。"
    n "（素世推过来一张手写清单：拍摄时段、站位、要抓拍的三个瞬间。精细到让人不安。）"
    soyo "还有一个请求。拍灯的时候……不要只拍她唱歌。拍她笑的时候。"
    show anon normal at stage_right
    anon "为什么。"
    show soyo sad at stage_left
    soyo "……因为有人需要被证明，她在这里是幸福的。"
    show soyo happy at stage_left
    soyo "开玩笑的。别用那种眼神看我。"

    menu:
        "接受交易——但我也要知道你在交易什么":
            $ love_soyo += 2
            show soyo normal at stage_left
            soyo "……贪心哦。"
            soyo "那好。我交易的，是\u201c一个我不能被替代的位置\u201d。"
            show anon sad at stage_right
            anon_in "她说出口的时候，反而轻松了。"
        "我帮你演，但我不当你手里的人":
            $ love_soyo += 1
            $ saw_crack += 1
            n "（素世的手在杯沿停了一下。只有一下。）"
            show soyo shy at stage_left
            soyo "……呵呵。真可惜，说晚了半拍。"
        "\u201c素世同学真是完美呢。\u201d":
            $ anon_flag += 1
            show soyo happy at stage_left
            soyo "哎呀，谢谢。我最喜欢这种恰到好处称赞。"
            show anon normal at stage_right
            anon_in "她的道谢，也像商品一样包装完好。"

    scene bg oldroom
    show soyo normal at stage_left
    show anon normal at stage_right
    with dissolve
    n "（旧练习室 ／ 黄昏 18:50 ／ 无人的音乐教室）"
    n "（素世来取一样\u201c很久以前留在这里的东西\u201d——一只旧谱夹。她翻开第一页，指腹压住一个签名，停了三秒。）"

    show soyo sad at stage_left
    soyo "……这里不能待太久。我们走吧。"
    show anon normal at stage_right
    anon "你刚才那个表情。"
    soyo "我没有表情。"
    anon "你有。就是那种——\u201c温柔用完，还没充电\u201d的表情。"
    show soyo happy at stage_left
    soyo "（笑）爱音酱，观察力用错地方很可惜。"
    show anon normal at stage_right
    anon "那我教你怎么用在正确的地方。你把手抬起来盖住脸的时候，最不像你。"
    anon "那种姿势是\u201c我在做决定，而且我已经决定了\u201d。你不是温柔，你是在开会。"
    n "（空气断了。素世把谱夹合上，动作很轻，像怕它碎。）"
    show soyo sad at stage_left
    soyo "……你知道吗。你这种自以为是的人，我见过很多次。"
    soyo "回国之后没地方去、又急着被夸的那种人，通常——"
    anon "通常什么。"
    show soyo normal at stage_left
    soyo "……对不起。"
    soyo "对不起，爱音酱。我不该说那种话。今天到这里为止。"
    n "（她恢复得很快，快得残忍。白天的笑重新挂好，边角压平。）"
    show soyo happy at stage_left
    show anon sad at stage_right
    anon_in "她道歉的语气，比刚才那句伤人的话更像真心。"
    anon_in "所以更可怕。"

    menu:
        "\u201c你说中了。我确实是那种人。所以你那句不是骂我，是认亲。\u201d":
            $ love_soyo += 2
            n "（那只压平笑容的手，松开了。）"
            show soyo shy at stage_left
            soyo "…………认亲。亏你想得出来。"
            soyo "但是，我收下了。这种话，一天只能听一次。"
        "\u201c我不还手。因为你手在抖。\u201d":
            $ love_soyo += 2
            $ saw_crack += 1
            n "（素世低头看了一眼自己的手，把它插进袋里。）"
            show soyo sad at stage_left
            soyo "……爱音酱，温柔得太没技巧了。"
            show anon normal at stage_right
            anon "对付月之森大小姐，技巧没有用。"
        "\u201c没关系，我不在意。\u201d":
            show soyo happy at stage_left
            soyo "呵呵。爱音酱真是，又大度又开朗呢。"
            n "（她的笑容重新变得完美。完美了一圈。）"
            show anon sad at stage_right
            anon_in "完蛋。我怎么感觉，被关到门外了。"

    scene bg konbini
    show soyo normal at stage_left
    show anon normal at stage_right
    with dissolve
    n "（便利店门口 ／ 夜 21:30 ／ 招牌的白光落在湿路上）"
    n "（爱音撞见素世手里拿着两杯热可可，站了很久，然后把其中一杯放回货架。）"

    anon "素世同学。你在演\u201c我买多了\u201d的独角戏吗。"
    show soyo sad at stage_left
    soyo "……被看到了啊。真丢人。"
    show anon normal at stage_right
    anon "一杯是给自己的，另一杯是给\u201c某个还会接的人\u201d。"
    soyo "（很轻）……我以前，只要递出去，一定有人接。"
    soyo "现在我递出去，需要理由。理由是\u201c因为我们关系好\u201d。可是——"
    soyo "……\u201c因为我们关系好\u201d这句话，要由对方先说，才算数。"
    anon "所以你等了二十分钟。"
    show soyo normal at stage_left
    soyo "我数了。我数东西很厉害。"
    show anon happy at stage_right
    anon "喂，那是我台词。"
    n "（素世终于露出一个不是\u201c温柔\u201d的笑。很小，很难看，很真。）"
    show soyo shy at stage_left
    soyo "爱音酱，我很贪心哦。我要的不是一段影片，我要的是——所有人都不能没有我。"
    show anon normal at stage_right
    anon "知道了。"
    soyo "……你不觉得可怕吗。"
    show anon happy at stage_right
    anon "可怕。但我可是运营担当。"
    anon "被人需要是流量。主动麻烦别人，才是留存。"
    anon "所以我给你一个更长期的方案：你也可以来麻烦我。不用带礼物，不用穿制服，不用安排打光。"
    show soyo normal at stage_left
    soyo "…………"
    soyo "那我先试一件小事。"
    show anon normal at stage_right
    anon "说。"
    show soyo happy at stage_left
    soyo "……可可，你帮我喝掉一杯。我乳糖不耐，又不想浪费。"
    anon "这叫麻烦？"
    soyo "这叫开始。"

    if love_soyo >= 4 and saw_crack >= 1:
        jump end_soyo_good
    else:
        jump end_soyo_normal

## 素世线结局 ##################################################################

label end_soyo_good:

    scene bg backstage
    show soyo normal at stage_left
    show anon normal at stage_right
    with dissolve
    n "（live house 后台 ／ 夜 ／ 演出后）"

    soyo "照片发出去了吗。"
    anon "发了。"
    show soyo normal at stage_left
    soyo "站位是按清单的？"
    show anon happy at stage_right
    anon "不是。我把你那张\u201c完美微笑\u201d裁掉了，用了你搬音箱时皱眉的。"
    show soyo normal at stage_left
    soyo "……为什么要用那种。"
    show anon normal at stage_right
    anon "因为评论区第一句是\u201c长崎同学看起来好温柔\u201d。第二句是\u201c她看起来像真的在场\u201d。"
    anon "第二句，是我最想拍到的。"
    n "（长久的沉默。）"
    show soyo sad at stage_left
    soyo "爱音酱。"
    soyo "……我大概，会说出很不好听的话。"
    show anon normal at stage_right
    anon "熟人才配说那种话，我懂。"
    show soyo sad at stage_left
    soyo "我很怕。怕有一天，乐队里没有人再需要我。到那时候，我大概连\u201c温柔\u201d都留不住。"
    anon "那就别留。"
    show anon happy at stage_right
    anon "剩下的那些，我这边收。我营业能力很强的。"
    n "（素世抬起手，做了一次那个手势——但这次不是挡住脸，是把手掌贴在爱音的手背上，慢慢放下来。）"
    show soyo shy at stage_left
    soyo "……这个动作，是\u201c最终决定\u201d的意思。"
    anon "决定什么。"
    soyo "决定不安排你。"

    n "—— 素世线 END「仮面の下も」 ——"
    system "感谢游玩《迷子でも、一緒に》测试版。"
    return



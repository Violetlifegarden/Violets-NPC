// 镜头演示：右键任意 NPC，镜头滑到侧面的机位并带上长焦/斜角，NPC 走动时镜头跟着转，最后自动交还视角。
// 说明：镜头动词都在 player 上（每个玩家各自一份视角），所以场景必须由想看镜头的那位玩家触发。
var SHOT_TICKS = 30;   // 滑到机位用 1.5 秒
var AIM_TICKS = 10;    // 跟拍转向用 0.5 秒
var HOLD_TICKS = 120;  // 一共占用镜头 6 秒
var shot = false;      // 镜头进行中：连点两下会让两个场景抢同一台相机

function interact(event) {
    var npc = event.getNpc();
    var player = event.getPlayer();
    if (shot) {
        player.sendMessage("[camera] 上一个镜头还没演完。");
        return;
    }
    shot = true;

    var nx = npc.getX(), ny = npc.getY(), nz = npc.getZ();
    var px = player.getX(), py = player.getY(), pz = player.getZ();

    // 侧机位：玩家与 NPC 连线的中点抬高 1.5 格，再向垂直方向偏 3 格，避免镜头正对着玩家的后背。
    var dx = nx - px, dz = nz - pz;
    var len = Math.sqrt(dx * dx + dz * dz);
    if (len < 0.001) { dx = 0; dz = 1; len = 1; }
    var camX = (px + nx) / 2 - dz / len * 3;
    var camY = (py + ny) / 2 + 1.5;
    var camZ = (pz + nz) / 2 + dx / len * 3;
    var lookY = ny + 1.2;

    var scene = stage.scene();
    npc.stopMoving();
    player.cameraTo(camX, camY, camZ, nx, lookY, nz, SHOT_TICKS);
    player.cameraFov(45, SHOT_TICKS);      // 长焦收紧（远景会显得更"电影"）
    player.cameraRoll(-6, SHOT_TICKS);     // 轻微荷兰角
    player.cameraClip(true);               // 机位与玩家之间有墙时，自动顶到墙前
    player.sendMessage("[camera] 镜头已接管，" + (HOLD_TICKS / 20) + " 秒后交还视角。");

    // 机位到位后让 NPC 走开，镜头只转不动，验证跟拍。
    scene.after(SHOT_TICKS + 10, function () {
        npc.say("我往旁边走走，镜头应该会跟着我。");
        npc.walkTo(nx + 4, ny, nz + 4, 0.6);
        player.cameraFov(65, 20);          // 推回广角，跟拍时能看到更多环境
        player.cameraTrack(npc, AIM_TICKS);
    });

    scene.after(HOLD_TICKS, function () {
        shot = false;
        player.cameraReset(20);            // 视角 + 焦距 + 横滚 + 防穿墙 一起交还
        npc.releaseMovement();
        player.sendMessage("[camera] 视角已交还。");
    });
}

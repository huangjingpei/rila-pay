package com.graddu.rilapay.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 控制台单页应用入口：/console 与 /console/ 转发到打包在 JAR 内的 index.html。
 * 路由使用 hash 模式（/console/#/orders），因此不需要为前端路由做服务端 fallback。
 */
@Controller
public class ConsolePageController {

    @GetMapping({"/console", "/console/"})
    public String consoleIndex() {
        return "forward:/console/index.html";
    }
}

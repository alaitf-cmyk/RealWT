package com.alai.manager;

/** Протокол обмена телефон <-> часы (системный канал связи). */
final class Proto {
    private Proto() {}

    static final String CAP = "alai_watch";

    // телефон -> часы (MessageClient)
    static final String LIST = "/alai/list";
    static final String APPS = "/alai/apps";
    static final String STATUS = "/alai/status";
    static final String DELETE = "/alai/delete";
    static final String MKDIR = "/alai/mkdir";
    static final String OPEN = "/alai/open";
    static final String INSTALL = "/alai/install";
    static final String PULL = "/alai/pull";
    static final String LAUNCH = "/alai/launch";
    static final String UNINSTALL = "/alai/uninstall";
    static final String RENAME = "/alai/rename"; // arg: path\nновое имя
    static final String INFO = "/alai/info";
    static final String CANCEL = "/alai/cancel"; // arg: id задания
    static final String GETAPK = "/alai/getapk"; // arg: пакет\nid задания
    static final String CP = "/alai/cp"; // arg: src\ndstDir\n0|1 (1 = переместить)\nимя в папке назначения

    // часы -> телефон (MessageClient)
    static final String LIST_R = "/alai/list_r";
    static final String APPS_R = "/alai/apps_r";
    static final String STATUS_R = "/alai/status_r";
    static final String RES = "/alai/res";
    static final String INFO_R = "/alai/info_r";
    static final String PULL_DONE = "/alai/pull_done";

    // файлы (ChannelClient)
    static final String UP = "/alai/up/";     // часы -> телефон: /alai/up/<job>/<относительный путь>
    static final String DOWN = "/alai/down/"; // телефон -> часы
}

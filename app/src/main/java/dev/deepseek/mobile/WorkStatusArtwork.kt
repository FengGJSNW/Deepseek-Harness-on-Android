package dev.deepseek.mobile

/** Fixed SVG geometry from the user's v3 demo, lazily decoded once per icon. */
internal object WorkStatusArtwork {
    fun motion(kind: WorkStatusKind): StatusSvgScene =
        when (kind) {
            WorkStatusKind.TERMINAL -> terminalMotion
            WorkStatusKind.THINK -> thinkMotion
            WorkStatusKind.COMPACT -> compactMotion
            WorkStatusKind.READ -> readMotion
            WorkStatusKind.SEARCH -> searchMotion
            WorkStatusKind.EDIT -> editMotion
            WorkStatusKind.CREATE -> createMotion
            WorkStatusKind.WEB -> webMotion
            WorkStatusKind.MCP -> mcpMotion
            WorkStatusKind.TOOL -> toolMotion
            WorkStatusKind.AGENT -> agentMotion
            WorkStatusKind.WAIT -> waitMotion
            WorkStatusKind.UPLOAD -> uploadMotion
            WorkStatusKind.DOWNLOAD -> downloadMotion
            WorkStatusKind.RESPONSE -> responseMotion
        }

    fun still(kind: WorkStatusKind, phase: WorkStatusPhase): StatusSvgScene =
        when {
            phase == WorkStatusPhase.CANCELLED -> cancelStatic
            phase == WorkStatusPhase.QUEUED -> queueStatic
            kind == WorkStatusKind.TERMINAL && phase == WorkStatusPhase.COMPLETED ->
                terminalSuccessStatic
            kind == WorkStatusKind.TERMINAL && phase == WorkStatusPhase.FAILED ->
                terminalFailedStatic
            phase == WorkStatusPhase.FAILED -> errorStatic
            else ->
                when (kind) {
                    WorkStatusKind.TERMINAL -> terminalStatic
                    WorkStatusKind.THINK -> thinkStatic
                    WorkStatusKind.COMPACT -> compactStatic
                    WorkStatusKind.READ -> readStatic
                    WorkStatusKind.SEARCH -> searchStatic
                    WorkStatusKind.EDIT -> editStatic
                    WorkStatusKind.CREATE -> createStatic
                    WorkStatusKind.WEB -> webStatic
                    WorkStatusKind.MCP -> mcpStatic
                    WorkStatusKind.TOOL -> toolStatic
                    WorkStatusKind.AGENT -> agentStatic
                    WorkStatusKind.WAIT -> waitStatic
                    WorkStatusKind.UPLOAD -> uploadStatic
                    WorkStatusKind.DOWNLOAD -> downloadStatic
                    WorkStatusKind.RESPONSE -> responseStatic
                }
        }

    // Creation: draw a stroke, lift the brush, then let a small spark settle.
    private val createMotion by lazy {
        StatusSvgScene(
            5.6f,
            listOf(
                StatusSvgNode("M14 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"),
                StatusSvgNode("M6 16q3-5 5-2t5-2", track = "create-stroke"),
                StatusSvgNode("m11 12 7-9 3 3-8 8-3 1Z", track = "create-brush"),
                StatusSvgNode("m18 14 1 2 2 1-2 1-1 2-1-2-2-1 2-1Z", track = "create-spark"),
            ),
        )
    }
    private val createStatic by lazy {
        StatusSvgScene(
            1f,
            listOf(
                StatusSvgNode("M14 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"),
                StatusSvgNode("m11 12 7-9 3 3-8 8-3 1Z"),
                StatusSvgNode("M6 17h7"),
            ),
        )
    }

    private val terminalMotion by lazy {
        StatusSvgScene(
            6.2f,
            listOf(
                StatusSvgNode(
                    "M5.5 4.0H18.5a3.0 3.0 0 0 1 3.0 3.0V17.0a3.0 3.0 0 0 1 -3.0 3.0H5.5a3.0 3.0 0 0 1 -3.0 -3.0V7.0a3.0 3.0 0 0 1 3.0 -3.0Z",
                ),
                StatusSvgNode(
                    viewport = floatArrayOf(5.3f, 6.5f, 13.4f, 11.0f, 14.0f, 11.0f),
                    children =
                        listOf(
                            StatusSvgNode(
                                track = "term-prompt",
                                children =
                                    listOf(
                                        StatusSvgNode("m1 2 3 3-3 3"),
                                        StatusSvgNode("M7 8h5", track = "term-cursor"),
                                    ),
                            ),
                            StatusSvgNode(
                                track = "term-log",
                                children =
                                    listOf(
                                        StatusSvgNode("M1 1.2H12", track = "term-line0"),
                                        StatusSvgNode("M1 4.5H8.5", track = "term-line1"),
                                        StatusSvgNode("M1 7.8H10.5", track = "term-line2"),
                                    ),
                            ),
                        ),
                ),
            ),
        )
    }
    // A stable thought bubble is recognisable from frame zero; no crossing connector strokes.
    private val thinkMotion by lazy {
        StatusSvgScene(
            2.8f,
            listOf(
                StatusSvgNode("M5 18.5 3 21l.6-5A8.5 8.5 0 1 1 5 18.5Z"),
                StatusSvgNode(
                    "M6 11a1 1 0 1 0 2 0a1 1 0 1 0-2 0Z",
                    track = "thought-dot0",
                    fill = true,
                ),
                StatusSvgNode(
                    "M11 11a1 1 0 1 0 2 0a1 1 0 1 0-2 0Z",
                    track = "thought-dot1",
                    fill = true,
                ),
                StatusSvgNode(
                    "M16 11a1 1 0 1 0 2 0a1 1 0 1 0-2 0Z",
                    track = "thought-dot2",
                    fill = true,
                ),
            ),
        )
    }
    private val compactMotion by lazy {
        StatusSvgScene(
            5.8f,
            listOf(
                StatusSvgNode("M5 4H3v16h2m.8-10L8 12l-2.2 2", track = "compact-left"),
                StatusSvgNode("M19 4h2v16h-2m-.8-10L16 12l2.2 2", track = "compact-right"),
                StatusSvgNode("M8 6.5H16", track = "compact-line0"),
                StatusSvgNode("M9 10.2H15", track = "compact-line1"),
                StatusSvgNode("M8 13.8H16", track = "compact-line2"),
                StatusSvgNode("M9 17.5H15", track = "compact-line3"),
                StatusSvgNode(
                    "M10.2 9.5H13.799999999999999a1.0 1.0 0 0 1 1.0 1.0V13.5a1.0 1.0 0 0 1 -1.0 1.0H10.2a1.0 1.0 0 0 1 -1.0 -1.0V10.5a1.0 1.0 0 0 1 1.0 -1.0Z",
                    track = "compact-package",
                ),
                StatusSvgNode("M10.7 12h2.6", track = "compact-package-line"),
            ),
        )
    }
    private val readMotion by lazy {
        StatusSvgScene(
            5.2f,
            listOf(
                StatusSvgNode(
                    track = "read-page",
                    children =
                        listOf(
                            StatusSvgNode("M5.5 3h8.5l4 4v14H5.5zM14 3v5h4"),
                            StatusSvgNode("M8.5 10.5H15.5", track = "read-line0"),
                            StatusSvgNode("M8.5 13.8H15", track = "read-line1"),
                            StatusSvgNode("M8.5 17H13.3", track = "read-line2"),
                            StatusSvgNode(
                                "M7.2 10h9",
                                track = "read-scan",
                                width = 2.2f,
                                alpha = 0.75f,
                            ),
                        ),
                ),
            ),
        )
    }
    private val searchMotion by lazy {
        StatusSvgScene(
            5.1f,
            listOf(
                StatusSvgNode("M3.5 5h9", track = "search-row0", alpha = 0.48f),
                StatusSvgNode("M3.5 9h12", track = "search-row1", alpha = 0.48f),
                StatusSvgNode("M3.5 13h8", track = "search-row2", alpha = 0.48f),
                StatusSvgNode("M3.5 17h11", track = "search-row3", alpha = 0.48f),
                StatusSvgNode(
                    "M4.0 12.1H12.0a1.0 1.0 0 0 1 1.0 1.0V13.2a1.0 1.0 0 0 1 -1.0 1.0H4.0a1.0 1.0 0 0 1 -1.0 -1.0V13.1a1.0 1.0 0 0 1 1.0 -1.0Z",
                    track = "search-hit",
                    fill = true,
                ),
                StatusSvgNode(
                    track = "search-lens",
                    children =
                        listOf(
                            StatusSvgNode("M5.6 10.0a5.4 5.4 0 1 0 10.8 0a5.4 5.4 0 1 0 -10.8 0Z"),
                            StatusSvgNode("m15 14 5 5"),
                        ),
                ),
            ),
        )
    }
    private val editMotion by lazy {
        StatusSvgScene(
            5.6f,
            listOf(
                StatusSvgNode("M13 3.5H4.5v17H19v-8"),
                StatusSvgNode("M7.5 11h6", track = "edit-old"),
                StatusSvgNode("M7.5 13h8", track = "edit-new1"),
                StatusSvgNode("M7.5 17h6", track = "edit-new2"),
                StatusSvgNode(
                    track = "edit-pen",
                    children =
                        listOf(
                            StatusSvgNode("m1 8 1.1-3.7L7 0l2.6 2.6-5 5Z"),
                        ),
                ),
            ),
        )
    }
    private val webMotion by lazy {
        StatusSvgScene(
            6.0f,
            listOf(
                StatusSvgNode(
                    track = "web-globe",
                    children =
                        listOf(
                            StatusSvgNode("M3.0 12.0a9.0 9.0 0 1 0 18.0 0a9.0 9.0 0 1 0 -18.0 0Z"),
                            StatusSvgNode(
                                "M7.8 12.0a4.2 9.0 0 1 0 8.4 0a4.2 9.0 0 1 0 -8.4 0Z",
                                track = "web-meridian",
                            ),
                            StatusSvgNode("M4 9h16M4 15h16"),
                            StatusSvgNode(
                                "M12 3a9 9 0 0 1 9 9",
                                track = "web-request",
                                width = 2.5f,
                            ),
                        ),
                ),
                StatusSvgNode(
                    track = "web-page",
                    children =
                        listOf(
                            StatusSvgNode(
                                "M5.9 4.0H18.1a2.4 2.4 0 0 1 2.4 2.4V17.6a2.4 2.4 0 0 1 -2.4 2.4H5.9a2.4 2.4 0 0 1 -2.4 -2.4V6.4a2.4 2.4 0 0 1 2.4 -2.4Z",
                            ),
                            StatusSvgNode("M4 8h16M6 6h.1m2 0h.1"),
                            StatusSvgNode("M7 12h10", track = "web-content1"),
                            StatusSvgNode("M7 16h7", track = "web-content2"),
                        ),
                ),
            ),
        )
    }
    private val mcpMotion by lazy {
        StatusSvgScene(
            5.5f,
            listOf(
                StatusSvgNode(
                    track = "mcp-plug",
                    children =
                        listOf(
                            StatusSvgNode("M8 4v3m8-3v3M6 7h12v3a6 6 0 0 1-12 0Z"),
                        ),
                ),
                StatusSvgNode("M12 16v5M8 21h8"),
                StatusSvgNode("M12 17v3", track = "mcp-signal", width = 3.0f),
                StatusSvgNode("M3.5 10.5h-1m1 4h-1m18-4h1m-1 4h1", track = "mcp-pulse"),
            ),
        )
    }
    private val toolMotion by lazy {
        StatusSvgScene(
            5.5f,
            listOf(
                StatusSvgNode(
                    track = "tool-gear-v2",
                    children =
                        listOf(
                            StatusSvgNode(
                                "m10 3-.7 3-2 .9-2.7-1.5-2 3.4 2.2 2v2.4l-2.2 2 2 3.4 2.7-1.5 2 .9.7 3h4l.7-3 2-.9 2.7 1.5 2-3.4-2.2-2v-2.4l2.2-2-2-3.4-2.7 1.5-2-.9-.7-3Z",
                            ),
                            StatusSvgNode("M9.0 12.0a3.0 3.0 0 1 0 6.0 0a3.0 3.0 0 1 0 -6.0 0Z"),
                        ),
                ),
                StatusSvgNode("M19.5 3v4m-2-2h4", track = "tool-spark"),
            ),
        )
    }
    private val agentMotion by lazy {
        StatusSvgScene(
            6.3f,
            listOf(
                StatusSvgNode(
                    "M12 3 13.5 7 17.5 8.5 13.5 10 12 14 10.5 10 6.5 8.5 10.5 7Z",
                    track = "agent-core-v2",
                ),
                StatusSvgNode("M12 13v2m0 0-6 2m6-2 6 2", track = "agent-branches"),
                StatusSvgNode(
                    "M3.2 19.0a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0 -4.6 0Z",
                    track = "agent-child1",
                ),
                StatusSvgNode(
                    "M16.2 19.0a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0 -4.6 0Z",
                    track = "agent-child2",
                ),
                StatusSvgNode("M4.5 19h2m11 0h2", track = "agent-child-task"),
            ),
        )
    }
    private val waitMotion by lazy {
        StatusSvgScene(
            5.9f,
            listOf(
                StatusSvgNode(
                    "M3.4 12.0a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z",
                    track = "wait-dot0",
                    fill = true,
                ),
                StatusSvgNode(
                    "M10.4 12.0a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z",
                    track = "wait-dot1",
                    fill = true,
                ),
                StatusSvgNode(
                    "M17.4 12.0a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z",
                    track = "wait-dot2",
                    fill = true,
                ),
                StatusSvgNode(
                    track = "wait-clock",
                    children =
                        listOf(
                            StatusSvgNode("M5.0 12.0a7.0 7.0 0 1 0 14.0 0a7.0 7.0 0 1 0 -14.0 0Z"),
                            StatusSvgNode(
                                track = "wait-hand",
                                viewCenter = true,
                                children =
                                    listOf(
                                        StatusSvgNode("M12 7.5v4.5l3 1.5"),
                                    ),
                            ),
                        ),
                ),
            ),
        )
    }
    private val uploadMotion by lazy {
        StatusSvgScene(
            5.8f,
            listOf(
                StatusSvgNode("M3.5 14v6h17v-6"),
                StatusSvgNode(
                    track = "upload-arrow",
                    children =
                        listOf(
                            StatusSvgNode("M12 14V5m-3.5 3.5L12 5l3.5 3.5"),
                        ),
                ),
                StatusSvgNode(
                    "M6.0 16.0H7.5a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H6.0a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "upload-bar0",
                    fill = true,
                ),
                StatusSvgNode(
                    "M9.5 16.0H11.0a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H9.5a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "upload-bar1",
                    fill = true,
                ),
                StatusSvgNode(
                    "M13.0 16.0H14.5a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H13.0a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "upload-bar2",
                    fill = true,
                ),
                StatusSvgNode(
                    "M16.5 16.0H18.0a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H16.5a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "upload-bar3",
                    fill = true,
                ),
            ),
        )
    }
    private val downloadMotion by lazy {
        StatusSvgScene(
            5.8f,
            listOf(
                StatusSvgNode("M3.5 14v6h17v-6"),
                StatusSvgNode(
                    track = "download-arrow",
                    children =
                        listOf(
                            StatusSvgNode("M12 5v9m-3.5-3.5L12 14l3.5-3.5"),
                        ),
                ),
                StatusSvgNode(
                    "M6.0 16.0H7.5a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H6.0a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "download-bar0",
                    fill = true,
                ),
                StatusSvgNode(
                    "M9.5 16.0H11.0a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H9.5a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "download-bar1",
                    fill = true,
                ),
                StatusSvgNode(
                    "M13.0 16.0H14.5a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H13.0a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "download-bar2",
                    fill = true,
                ),
                StatusSvgNode(
                    "M16.5 16.0H18.0a0.5 0.5 0 0 1 0.5 0.5V17.5a0.5 0.5 0 0 1 -0.5 0.5H16.5a0.5 0.5 0 0 1 -0.5 -0.5V16.5a0.5 0.5 0 0 1 0.5 -0.5Z",
                    track = "download-bar3",
                    fill = true,
                ),
            ),
        )
    }
    private val responseMotion by lazy {
        StatusSvgScene(
            5.5f,
            listOf(
                StatusSvgNode(
                    track = "response-bubble",
                    children =
                        listOf(
                            StatusSvgNode("M3.5 3.5h17v14h-11l-6 3Z"),
                            StatusSvgNode("M7.3 7.8H16.5", track = "response-line0"),
                            StatusSvgNode("M7.3 11.2H15.5", track = "response-line1"),
                            StatusSvgNode("M7.3 14.3H12.5", track = "response-line2"),
                        ),
                ),
            ),
        )
    }
    private val thinkStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M10.5 3.5 12.5 8l4.5 2-4.5 2-2 4.5L8.5 12 4 10l4.5-2Z"),
                StatusSvgNode("M18 13.5 19.1 16l2.4 1.1-2.4 1.1L18 20.5l-1.1-2.3-2.4-1.1 2.4-1.1Z"),
            ),
        )
    }
    private val terminalStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode(
                    "M5.8 4.4H18.2a3.0 3.0 0 0 1 3.0 3.0V16.6a3.0 3.0 0 0 1 -3.0 3.0H5.8a3.0 3.0 0 0 1 -3.0 -3.0V7.4a3.0 3.0 0 0 1 3.0 -3.0Z",
                ),
                StatusSvgNode("m7 9 3 3-3 3"),
                StatusSvgNode("M13 15h4"),
            ),
        )
    }
    private val compactStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M5.5 4.5H3.5v15h2m.5-10 3 2.5L6 14.5"),
                StatusSvgNode("M18.5 4.5h2v15h-2m-.5-10-3 2.5 3 2.5"),
                StatusSvgNode("M11 7h2m-2 5h2m-2 5h2"),
            ),
        )
    }
    private val readStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M6 3h8l4 4v14H6zM14 3v5h4"),
                StatusSvgNode("M9 11h6"),
                StatusSvgNode("M9 14h6"),
                StatusSvgNode("M9 17h4"),
            ),
        )
    }
    private val searchStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M4 5h4M4 19h7", alpha = 0.4f),
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode("M4.9 10.5a5.6 5.6 0 1 0 11.2 0a5.6 5.6 0 1 0 -11.2 0Z"),
                            StatusSvgNode("m14.5 14.5 5 5"),
                        ),
                ),
            ),
        )
    }
    private val editStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M13 4H5v16h14v-7"),
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode("m10 13 1-4 6-6 3 3-6 6-4 1Z"),
                            StatusSvgNode("m15.5 4.5 3 3"),
                        ),
                ),
                StatusSvgNode("M8 17h8"),
            ),
        )
    }
    private val webStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M3.0 12.0a9.0 9.0 0 1 0 18.0 0a9.0 9.0 0 1 0 -18.0 0Z"),
                StatusSvgNode("M7.7 12.0a4.3 9.0 0 1 0 8.6 0a4.3 9.0 0 1 0 -8.6 0Z"),
                StatusSvgNode("M4 9h16M4 15h16"),
            ),
        )
    }
    private val mcpStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M12 17v4M7 16h10"),
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode("M8 3v4m8-4v4M6 7h12v3a6 6 0 0 1-12 0Z"),
                        ),
                ),
            ),
        )
    }
    private val toolStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode(
                                "m10 3-.7 3-2 .9-2.7-1.5-2 3.4 2.2 2v2.4l-2.2 2 2 3.4 2.7-1.5 2 .9.7 3h4l.7-3 2-.9 2.7 1.5 2-3.4-2.2-2v-2.4l2.2-2-2-3.4-2.7 1.5-2-.9-.7-3Z",
                            ),
                            StatusSvgNode("M9.0 12.0a3.0 3.0 0 1 0 6.0 0a3.0 3.0 0 1 0 -6.0 0Z"),
                        ),
                ),
            ),
        )
    }
    private val agentStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M4.0 12.0a8.0 8.0 0 1 0 16.0 0a8.0 8.0 0 1 0 -16.0 0Z"),
                StatusSvgNode("M12 5.5 14 10l4.5 2-4.5 2-2 4.5-2-4.5-4.5-2L10 10Z"),
            ),
        )
    }
    private val waitStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode(
                    "M3.35 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z",
                    fill = true,
                ),
                StatusSvgNode(
                    "M10.35 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z",
                    fill = true,
                ),
                StatusSvgNode(
                    "M17.35 12.0a1.65 1.65 0 1 0 3.3 0a1.65 1.65 0 1 0 -3.3 0Z",
                    fill = true,
                ),
            ),
        )
    }
    private val uploadStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M4 15v5h16v-5"),
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode("M12 15V4m-4 4 4-4 4 4"),
                        ),
                ),
            ),
        )
    }
    private val responseStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M4 4h16v12H9l-5 4z"),
                StatusSvgNode("M8 8h8"),
                StatusSvgNode("M8 12h5"),
            ),
        )
    }
    private val downloadStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M4 15v5h16v-5"),
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode("M12 4v11m-4-4 4 4 4-4"),
                        ),
                ),
            ),
        )
    }
    private val queueStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode(
                    children =
                        listOf(
                            StatusSvgNode("M6 3h12M6 21h12M8 3v4l4 5-4 5v4m8-18v4l-4 5 4 5v4"),
                        ),
                ),
            ),
        )
    }
    private val errorStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M3.0 12.0a9.0 9.0 0 1 0 18.0 0a9.0 9.0 0 1 0 -18.0 0Z"),
                StatusSvgNode("M12 7v6m0 4h.01"),
            ),
        )
    }
    private val cancelStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode("M3.0 12.0a9.0 9.0 0 1 0 18.0 0a9.0 9.0 0 1 0 -18.0 0Z"),
                StatusSvgNode("M8 12h8"),
            ),
        )
    }
    private val terminalSuccessStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode(
                    "M5.5 4.0H18.5a3.0 3.0 0 0 1 3.0 3.0V17.0a3.0 3.0 0 0 1 -3.0 3.0H5.5a3.0 3.0 0 0 1 -3.0 -3.0V7.0a3.0 3.0 0 0 1 3.0 -3.0Z",
                ),
                StatusSvgNode(
                    track = "finish-output",
                    children =
                        listOf(
                            StatusSvgNode("M6.5 9h11m-11 3h7m-7 3h9"),
                        ),
                ),
                StatusSvgNode("m7 12 3.5 3.5 6.5-7", track = "finish-check"),
            ),
        )
    }
    private val terminalFailedStatic by lazy {
        StatusSvgScene(
            .82f,
            listOf(
                StatusSvgNode(
                    "M5.5 4.0H18.5a3.0 3.0 0 0 1 3.0 3.0V17.0a3.0 3.0 0 0 1 -3.0 3.0H5.5a3.0 3.0 0 0 1 -3.0 -3.0V7.0a3.0 3.0 0 0 1 3.0 -3.0Z",
                ),
                StatusSvgNode(
                    track = "finish-output",
                    children =
                        listOf(
                            StatusSvgNode("M6.5 9h11m-11 3h7m-7 3h9"),
                        ),
                ),
                StatusSvgNode("m8 8 8 8m0-8-8 8", track = "finish-check"),
            ),
        )
    }
}

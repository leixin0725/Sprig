package com.sprig.ui;

/** 同一工作区内，文件使用文件服务返回的相对路径，话题使用节点 ID。 */
record ContentKey(String workspace, boolean file, String id) {}

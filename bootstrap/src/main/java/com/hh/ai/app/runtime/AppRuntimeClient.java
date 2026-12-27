/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hh.ai.app.runtime;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * 应用运行时（Docker 容器）客户端接口。
 *
 * <p>实现类：{@link DockerCliRuntimeClient}。所有方法不抛受检异常；控制类操作失败抛
 * {@code com.hh.ai.framework.exception.ServiceException}，消息已脱敏（不含宿主绝对路径/凭据）。</p>
 */
public interface AppRuntimeClient {

    /**
     * Docker 服务是否可用。
     *
     * @return 可用返回 true
     */
    boolean dockerAvailable();

    /**
     * 容器是否存在（含已停止状态）。
     *
     * @param containerName 容器名
     * @return 存在返回 true
     */
    boolean containerExists(String containerName);

    /**
     * 容器是否正在运行。
     *
     * @param containerName 容器名
     * @return 运行中返回 true
     */
    boolean isRunning(String containerName);

    /**
     * 查询容器完整 ID。
     *
     * @param containerName 容器名
     * @return 完整容器 ID；不存在或不可查询时返回 null
     */
    String containerId(String containerName);

    /**
     * 启动已存在的容器（已运行时幂等成功）。
     *
     * @param containerName 容器名
     */
    void startContainer(String containerName);

    /**
     * 停止容器（不存在或已停止时幂等不抛）。
     *
     * @param containerName 容器名
     */
    void stopContainer(String containerName);

    /**
     * 强制删除容器（不存在时幂等不抛）。
     *
     * @param containerName 容器名
     */
    void removeContainer(String containerName);

    /**
     * 强制删除命名卷（不存在时幂等不抛）。
     *
     * @param volumeName 卷名
     */
    void removeVolume(String volumeName);

    /**
     * 重启容器（已停止容器会被启动）。
     *
     * @param containerName 容器名
     */
    void restartContainer(String containerName);

    /**
     * 列出带 {@code hh.app.managed=true} 且（kind 非空时）{@code hh.app.kind={kind}} 标签的容器名。
     *
     * @param kind 受管资源类型；为 null 或空白时表示不按类型过滤
     * @return 容器名列表；Docker 不可用时返回空列表
     */
    List<String> listManagedContainers(String kind);

    /**
     * 兼容既有调用：等价于 {@code listManagedContainers(null)}。
     *
     * @return 容器名列表；Docker 不可用时返回空列表
     */
    default List<String> listManagedContainers() {
        return listManagedContainers(null);
    }

    /**
     * 创建并启动容器（{@code docker run -d}）；若同名容器已存在会先删除再创建。
     *
     * @param spec 容器规格
     * @return 新容器完整 ID
     */
    String createContainer(ContainerSpec spec);

    /**
     * 在容器内执行命令（{@code docker exec}）。不抛异常，通过 {@link ExecResult} 体现结果。
     *
     * @param containerName 容器名
     * @param command       命令及参数（需要 shell 特性时由调用方传 {@code sh -lc ...}）
     * @param timeout       超时；空/非正数时使用配置的默认工具超时
     * @return 执行结果
     */
    ExecResult exec(String containerName, List<String> command, Duration timeout);

    /**
     * 从容器复制文件/目录到宿主机路径（{@code docker cp}），自动创建宿主机父目录。
     *
     * @param containerName 容器名
     * @param containerPath 容器内路径
     * @param hostPath      宿主机目标路径
     * @return 成功且目标存在返回 true；失败返回 false（不抛异常）
     */
    boolean copyFromContainer(String containerName, String containerPath, Path hostPath);

    /**
     * 检测宿主 127.0.0.1 上的端口是否空闲（可被预览容器绑定）。
     *
     * @param port 端口（1-65535）
     * @return 空闲返回 true
     */
    boolean isPortFree(int port);
}

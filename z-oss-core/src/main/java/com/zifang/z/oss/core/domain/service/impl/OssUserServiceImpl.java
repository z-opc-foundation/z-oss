package com.zifang.z.oss.core.domain.service.impl;

import com.zifang.util.core.lang.RandomUtil;
import com.zifang.z.meta.api.annotation.BizMethod;
import com.zifang.z.oss.common.exception.OssException;
import com.zifang.z.oss.core.domain.entity.OssUser;
import com.zifang.z.oss.core.domain.mapper.OssUserMapper;
import com.zifang.z.oss.core.domain.service.IOssUserService;
import com.zifang.z.oss.core.domain.support.AbstractRepositoryService;
import com.zifang.z.oss.core.metadata.OssMetadataRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 用户服务实现（元数据仓储抽象，可落 MySQL / 本地文件 / 内存）
 */
@Service
public class OssUserServiceImpl extends AbstractRepositoryService<OssUser, OssUserMapper>
        implements IOssUserService {

    private final OssMetadataRepository metadataRepository;

    public OssUserServiceImpl(OssMetadataRepository metadataRepository,
                              ObjectProvider<OssUserMapper> mapperProvider) {
        super(OssUser.class, mapperProvider.getIfAvailable());
        this.metadataRepository = metadataRepository;
    }

    @Override
    @BizMethod(name = "getByAccessKey", module = "z-oss", description = "", operation = BizMethod.Operation.QUERY)
    public OssUser getByAccessKey(String accessKey) {
        return metadataRepository.findUserByAccessKey(accessKey);
    }

    @Override
    @BizMethod(name = "getByUsername", module = "z-oss", description = "", operation = BizMethod.Operation.QUERY)
    public OssUser getByUsername(String username) {
        return metadataRepository.findUserByUsername(username);
    }

    @Override
    @BizMethod(name = "verifyCredentials", module = "z-oss", description = "", operation = BizMethod.Operation.ACTION)
    public boolean verifyCredentials(String accessKey, String secretKey) {
        OssUser user = getByAccessKey(accessKey);
        if (user == null) {
            return false;
        }
        return user.getSecretKey().equals(secretKey);
    }

    @Override
    @BizMethod(name = "createUser", module = "z-oss", description = "", operation = BizMethod.Operation.CREATE)
    public OssUser createUser(String username, String secretKey) {
        OssUser user = new OssUser();
        user.setUsername(username);
        user.setAccessKey(generateAccessKey());
        user.setSecretKey(secretKey);
        user.setStatus(1);
        metadataRepository.saveUser(user);
        return user;
    }

    @Override
    @BizMethod(name = "register", module = "z-oss", description = "", operation = BizMethod.Operation.CREATE)
    public OssUser register(String username, String password) {
        // 检查用户名是否已存在
        OssUser existUser = metadataRepository.findUserByUsername(username);
        if (existUser != null) {
            throw new OssException(400, "Username already exists");
        }

        // 创建新用户
        OssUser user = new OssUser();
        user.setUsername(username);
        user.setAccessKey(generateAccessKey());
        user.setSecretKey(password); // 实际生产中应该加密存储
        user.setStatus(1);
        metadataRepository.saveUser(user);
        return user;
    }

    @Override
    @BizMethod(name = "login", module = "z-oss", description = "", operation = BizMethod.Operation.ACTION)
    public OssUser login(String username, String password) {
        // 根据用户名查询用户
        OssUser user = metadataRepository.findUserByUsername(username);
        if (user == null) {
            throw new OssException(401, "Invalid username or password");
        }

        // 验证密码
        if (!user.getSecretKey().equals(password)) {
            throw new OssException(401, "Invalid username or password");
        }

        // 检查用户状态
        if (user.getStatus() != 1) {
            throw new OssException(403, "User is disabled");
        }

        return user;
    }

    @Override
    @BizMethod(name = "updateUser", module = "z-oss", description = "", operation = BizMethod.Operation.UPDATE)
    public OssUser updateUser(String accessKey, String username) {
        OssUser user = getByAccessKey(accessKey);
        if (user == null) {
            throw new OssException(404, "User not found");
        }

        // 检查新用户名是否已被占用
        if (username != null && !username.equals(user.getUsername())) {
            OssUser existUser = metadataRepository.findUserByUsername(username);
            if (existUser != null) {
                throw new OssException(400, "Username already exists");
            }
            user.setUsername(username);
        }

        metadataRepository.updateUser(user);
        return user;
    }

    @Override
    @BizMethod(name = "resetAccessKey", module = "z-oss", description = "", operation = BizMethod.Operation.ACTION)
    public OssUser resetAccessKey(String accessKey) {
        OssUser user = getByAccessKey(accessKey);
        if (user == null) {
            throw new OssException(404, "User not found");
        }

        // 生成新的AK/SK
        user.setAccessKey(generateAccessKey());
        user.setSecretKey(generateSecretKey());
        metadataRepository.updateUser(user);
        return user;
    }

    @Override
    @BizMethod(name = "changePassword", module = "z-oss", description = "", operation = BizMethod.Operation.UPDATE)
    public void changePassword(String accessKey, String oldPassword, String newPassword) {
        OssUser user = getByAccessKey(accessKey);
        if (user == null) {
            throw new OssException(404, "User not found");
        }

        // 验证旧密码
        if (!user.getSecretKey().equals(oldPassword)) {
            throw new OssException(400, "Old password is incorrect");
        }

        // 更新密码
        user.setSecretKey(newPassword);
        metadataRepository.updateUser(user);
    }

    private String generateAccessKey() {
        return "zoss_" + RandomUtil.uuidShort(16);
    }

    private String generateSecretKey() {
        return RandomUtil.uuidCompact();
    }
}

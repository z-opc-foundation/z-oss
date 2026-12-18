package com.zifang.z.oss.core.domain.support;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.service.IService;

import java.io.Serializable;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * 业务 Service 的基类：保留 {@link IService} 接口兼容（历史公开 API），
 * 但不再要求容器里必须有 MyBatis-Plus Mapper —— 元数据读写由 {@code OssMetadataRepository}
 * 承担；这里的 IService 原生 Wrapper 方法只在 Mapper 存在（mysql 后端）时可用，
 * 无数据库后端调用会得到明确异常。
 */
public abstract class AbstractRepositoryService<T, M extends BaseMapper<T>> implements IService<T> {

    private final Class<T> entityClass;
    private final M mapper;

    protected AbstractRepositoryService(Class<T> entityClass, M mapper) {
        this.entityClass = entityClass;
        this.mapper = mapper;
    }

    @Override
    public M getBaseMapper() {
        if (mapper == null) {
            throw new IllegalStateException(
                    "当前元数据后端未装配 MyBatis-Plus Mapper，IService 原生 Wrapper 操作不可用；"
                            + "请使用业务方法或切换 oss.metadata.backend=mysql");
        }
        return mapper;
    }

    @Override
    public Class<T> getEntityClass() {
        return entityClass;
    }

    @Override
    public boolean saveBatch(Collection<T> entityList, int batchSize) {
        M m = getBaseMapper();
        boolean ok = true;
        if (entityList != null) {
            for (T e : entityList) {
                ok = m.insert(e) > 0 && ok;
            }
        }
        return ok;
    }

    @Override
    public boolean saveOrUpdateBatch(Collection<T> entityList, int batchSize) {
        M m = getBaseMapper();
        boolean ok = true;
        if (entityList != null) {
            for (T e : entityList) {
                if (idOf(e) == null) {
                    ok = m.insert(e) > 0 && ok;
                } else {
                    ok = m.updateById(e) > 0 && ok;
                }
            }
        }
        return ok;
    }

    @Override
    public boolean updateBatchById(Collection<T> entityList, int batchSize) {
        M m = getBaseMapper();
        boolean ok = true;
        if (entityList != null) {
            for (T e : entityList) {
                ok = m.updateById(e) > 0 && ok;
            }
        }
        return ok;
    }

    @Override
    public boolean saveOrUpdate(T entity) {
        M m = getBaseMapper();
        if (idOf(entity) == null) {
            return m.insert(entity) > 0;
        }
        return m.updateById(entity) > 0;
    }

    @Override
    public T getOne(Wrapper<T> queryWrapper, boolean throwEx) {
        return getBaseMapper().selectOne(queryWrapper, throwEx);
    }

    @Override
    public Optional<T> getOneOpt(Wrapper<T> queryWrapper, boolean throwEx) {
        return Optional.ofNullable(getBaseMapper().selectOne(queryWrapper, throwEx));
    }

    @Override
    public Map<String, Object> getMap(Wrapper<T> queryWrapper) {
        List<Map<String, Object>> rows = getBaseMapper().selectMaps(queryWrapper);
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V> V getObj(Wrapper<T> queryWrapper, Function<? super Object, V> mapperFn) {
        List<Object> rows = getBaseMapper().selectObjs(queryWrapper);
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        return mapperFn == null ? (V) rows.get(0) : mapperFn.apply(rows.get(0));
    }

    private Object idOf(T entity) {
        if (entity == null) {
            return null;
        }
        try {
            Method m = entity.getClass().getMethod("getId");
            return m.invoke(entity);
        } catch (Exception e) {
            return null;
        }
    }
}

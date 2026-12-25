package com.yichao.evilgodxu.update

import com.yichao.evilgodxu.data.persistence.PersistedData
import com.yichao.evilgodxu.data.persistence.PersistedFileKind

// 待更新信息落点；名字即持久化标识，与数据层存储登记共用
val UPDATE_STORE = PersistedData("update", PersistedFileKind.DATA_STORE_JSON)

package kdec.ierp8.showcloud.showapp.form;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EventObject;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.metadata.IDataEntityProperty;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.datamodel.events.PropertyChangedArgs;
import kd.bos.form.control.Button;
import kd.bos.form.control.events.ItemClickEvent;
import kd.bos.form.plugin.AbstractFormPlugin;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.BusinessDataServiceHelper;

/**
 * 消毒方案“分配组织”动态表单插件
 * 1. 表单打开时，将方案组织分录（kdec_xd_scheme_org）中已分配的使用组织回填到使用组织字段；
 * 2. 使用组织字段值变更时，逐项校验所选组织是否已被其他最新版本方案引用；命中时提示“{组织名称}被其他方案引用了”并清空该项；
 * 3. 点击“确定”时，若所有组织均通过校验，则将所选组织内码列表回调给列表插件并关闭对话框；点击“取消”时仅关闭对话框。
 *
 * 与列表插件（XdSchemeListPlugin）的约定：
 * 1. 方案内码通过打开参数 CustomParams 传入，键为 {@link #PARAM_SCHEME_ID}（也兼容写入页面缓存同名键），值可为 Long、数字字符串或方案 DynamicObject；
 * 2. 使用组织字段标识优先使用 {@link #FIELD_USE_ORG}（多选基础资料组织字段）；
 * 3. 确定按钮标识使用 {@link #BTN_OK}，取消按钮标识使用 {@link #BTN_CANCEL}（普通按钮或工具栏按钮均可）；
 * 4. 确认后通过 returnDataToParent 回调 List&lt;Object&gt;，元素为所选使用组织的内码（bos_org.id），取消时不回调任何数据。
 */
public class XdSchemeAssignOrgFormPlugin extends AbstractFormPlugin {

    private static final Log logger = LogFactory.getLog(XdSchemeAssignOrgFormPlugin.class);

    /** 方案内码的打开参数键 */
    public static final String PARAM_SCHEME_ID = "schemeId";
    /** 使用组织字段标识 */
    public static final String FIELD_USE_ORG = "kdec_use_org";
    /** 多选基础资料选中项中承载真实基础资料对象的属性名 */
    public static final String FIELD_MUL_ITEM_BASEDATA = "fbasedataid";
    /** 确定按钮标识 */
    public static final String BTN_OK = "btnok";
    /** 取消按钮标识 */
    public static final String BTN_CANCEL = "btncancel";

    /** 方案内码打开参数的候选键（列表插件动态构建表单时可能使用不同键名） */
    private static final String[] SCHEME_ID_PARAM_KEYS = {PARAM_SCHEME_ID, "kdec_scheme_id", "pkid"};
    /** 使用组织字段的候选标识 */
    private static final String[] USE_ORG_FIELD_KEYS = {FIELD_USE_ORG, "kdec_useorg", "useorg", "org"};
    /** 确定按钮的候选标识 */
    private static final String[] OK_BUTTON_KEYS = {BTN_OK, "btn_ok", "kdec_ok", "kdec_assign_ok"};
    /** 取消按钮的候选标识 */
    private static final String[] CANCEL_BUTTON_KEYS = {BTN_CANCEL, "btn_cancel", "kdec_cancel"};
    /** 对话框工具栏标识 */
    private static final String TOOLBAR_MAIN = "tbmain";

    private static final String ENTITY_SCHEME = "kdec_xd_scheme";
    private static final String ENTRY_ORG = "kdec_xd_scheme_org";
    private static final String FIELD_USE_ORG_ID = "kdec_use_org_id";
    private static final String FIELD_ORG_NAME = "name";
    private static final String KEY_VERSION_STATUS = "kdec_version_status";
    private static final String KEY_ID = "id";
    private static final String STATUS_LATEST = "latest";

    /**
     * 组织分录使用组织内码的查询路径（分录字段需带分录标识前缀）
     */
    private static final String PATH_ORG_ID = ENTRY_ORG + "." + FIELD_USE_ORG_ID;

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_ORG_REFERENCED = "XdSchemeAssignOrgFormPlugin_0";

    /** 已分配组织回显是否已完成，避免重复绑定时覆盖用户修改 */
    private boolean initialized = false;
    /** 标记插件正在回填或清理使用组织字段，避免 propertyChanged 重复触发校验 */
    private boolean adjusting = false;
    /** 使用组织字段的实际标识，表单打开后解析 */
    private String orgFieldKey;
    /** 当前方案内码，未取到时为 null */
    private Long schemeId;
    /** 本次请求内是否已处理过“确定”，避免 click 与 itemClick 重复回调 */
    private boolean confirmed;

    /**
     * 注册确定、取消按钮的点击监听（兼容普通按钮与工具栏按钮）
     */
    @Override
    public void registerListener(EventObject e) {
        super.registerListener(e);
        addItemClickListeners(TOOLBAR_MAIN);
        addClickListeners(OK_BUTTON_KEYS);
        addClickListeners(CANCEL_BUTTON_KEYS);
    }

    /**
     * 首次数据绑定完成后，解析参数并将方案已分配的使用组织回填到使用组织字段
     */
    @Override
    public void afterBindData(EventObject e) {
        super.afterBindData(e);
        if (initialized) {
            return;
        }
        initialized = true;
        resolveOrgFieldKey();
        schemeId = resolveSchemeId();
        fillAssignedOrgs();
    }

    /**
     * 使用组织字段值变更时，逐项校验所选组织是否已被其他最新版本方案引用；命中时提示并清空该项
     */
    @Override
    public void propertyChanged(PropertyChangedArgs e) {
        super.propertyChanged(e);
        resolveOrgFieldKey();
        if (adjusting || orgFieldKey == null || !orgFieldKey.equals(e.getProperty().getName())) {
            return;
        }
        checkAndRemoveConflictedOrgs();
    }

    /**
     * 普通“确定”“取消”按钮点击：确定时校验并回调，取消时仅关闭对话框
     */
    @Override
    public void click(EventObject evt) {
        super.click(evt);
        Object source = evt.getSource();
        if (source instanceof Button) {
            handleAction(((Button) source).getKey());
        }
    }

    /**
     * 工具栏“确定”“取消”按钮点击：确定时校验并回调，取消时仅关闭对话框
     */
    @Override
    public void itemClick(ItemClickEvent evt) {
        super.itemClick(evt);
        handleAction(evt.getItemKey());
    }

    /**
     * 按钮动作分发：确定时校验通过才回调并关闭；取消时直接关闭且不修改任何数据
     */
    private void handleAction(String itemKey) {
        if (itemKey == null) {
            return;
        }
        if (containsKey(OK_BUTTON_KEYS, itemKey)) {
            confirmAssign();
        } else if (containsKey(CANCEL_BUTTON_KEYS, itemKey)) {
            getView().close();
        }
    }

    /**
     * 点击“确定”：重新校验所选组织，仍存在被其他方案引用的组织时不关闭对话框、不回调；
     * 全部通过时将所选组织内码列表回调给列表插件并关闭对话框
     */
    private void confirmAssign() {
        // 同一次点击会同时触发 click 与 itemClick，只处理一次
        if (confirmed) {
            return;
        }
        confirmed = true;
        // 插件实例不跨请求保留状态，点击“确定”时需重新解析字段标识与方案内码
        resolveOrgFieldKey();
        resolveSchemeIdLazy();
        List<DynamicObject> orgs = readSelectedOrgs();
        Set<Long> occupiedIds = queryOccupiedOrgIds(collectOrgIds(orgs));
        if (!occupiedIds.isEmpty()) {
            showReferencedMessage(orgs, occupiedIds);
            return;
        }
        // 内码超过前端安全整数范围，按字符串回调，避免经前端往返后精度丢失
        List<Object> orgIds = new ArrayList<>();
        for (DynamicObject org : orgs) {
            orgIds.add(String.valueOf(orgIdOf(org)));
        }
        Object rawValue = orgFieldKey == null ? null : getModel().getValue(orgFieldKey);
        logger.info(String.format("分配组织确定：字段=%s，原始值类型=%s，选中组织数=%d，回调内码=%s", orgFieldKey,
                rawValue == null ? "null" : rawValue.getClass().getName(), orgIds.size(), orgIds));
        getView().returnDataToParent(orgIds);
        getView().close();
    }

    /**
     * 字段变更校验：逐项检查所选组织，命中时提示“{组织名称}被其他方案引用了”并从字段值中清空命中的组织
     */
    private void checkAndRemoveConflictedOrgs() {
        resolveSchemeIdLazy();
        List<DynamicObject> orgs = readSelectedOrgs();
        if (orgs.isEmpty()) {
            return;
        }
        Set<Long> occupiedIds = queryOccupiedOrgIds(collectOrgIds(orgs));
        if (occupiedIds.isEmpty()) {
            return;
        }
        showReferencedMessage(orgs, occupiedIds);
        List<DynamicObject> keptOrgs = new ArrayList<>();
        for (DynamicObject org : orgs) {
            Long orgId = toLong(orgIdOf(org));
            if (orgId == null || !occupiedIds.contains(orgId)) {
                keptOrgs.add(org);
            }
        }
        adjusting = true;
        try {
            // 多选字段回写剩余组织列表，单选字段回写单个组织；全部命中时清空字段值
            Object keptValue = keptOrgs.isEmpty() ? null : (isMultiValue() ? toIdArray(keptOrgs) : keptOrgs.get(0));
            getModel().setValue(orgFieldKey, keptValue);
            getView().updateView(orgFieldKey);
        } finally {
            adjusting = false;
        }
    }

    /**
     * 查询方案组织分录中已分配的使用组织并回填到使用组织字段；取不到方案内码时跳过回显
     */
    private void fillAssignedOrgs() {
        if (orgFieldKey == null || schemeId == null) {
            logger.warn("未获取到分配组织的方案内码，跳过已分配使用组织回显");
            return;
        }
        DynamicObject scheme = BusinessDataServiceHelper.loadSingle(schemeId, ENTITY_SCHEME);
        if (scheme == null) {
            logger.warn(String.format("消毒方案[%s]不存在，跳过已分配使用组织回显", schemeId));
            return;
        }
        DynamicObjectCollection orgRows = scheme.getDynamicObjectCollection(ENTRY_ORG);
        List<DynamicObject> orgs = new ArrayList<>();
        Set<Long> orgIds = new LinkedHashSet<>();
        for (DynamicObject row : orgRows) {
            DynamicObject org = row.getDynamicObject(FIELD_USE_ORG);
            Long orgId = org == null ? null : toLong(orgIdOf(org));
            if (orgId != null && orgIds.add(orgId)) {
                orgs.add(org);
            }
        }
        if (orgs.isEmpty()) {
            return;
        }
        adjusting = true;
        try {
            // 多选基础资料字段的取值须为内码数组（平台按内码加载基础资料）；单选取值形式时回写单个组织
            getModel().setValue(orgFieldKey, isMultiValue() ? toIdArray(orgs) : orgs.get(0));
            getView().updateView(orgFieldKey);
        } finally {
            adjusting = false;
        }
    }

    /**
     * 查询已被其他最新版本方案的组织分录引用的使用组织内码；schemeId 不为空时排除当前方案
     */
    private Set<Long> queryOccupiedOrgIds(Set<Long> orgIds) {
        Set<Long> occupiedIds = new LinkedHashSet<>();
        if (orgIds == null || orgIds.isEmpty()) {
            return occupiedIds;
        }
        List<QFilter> filters = new ArrayList<>();
        filters.add(new QFilter(PATH_ORG_ID, QCP.in, orgIds.toArray()));
        filters.add(new QFilter(KEY_VERSION_STATUS, QCP.equals, STATUS_LATEST));
        if (schemeId != null) {
            filters.add(new QFilter(KEY_ID, QCP.not_equals, schemeId));
        }
        // 一次性加载引用了所选组织的其他最新版本方案及其组织分录，避免逐个组织查询数据库
        DynamicObject[] otherSchemes = BusinessDataServiceHelper.load(ENTITY_SCHEME,
                ENTRY_ORG + "." + FIELD_USE_ORG, filters.toArray(new QFilter[0]));
        for (DynamicObject otherScheme : otherSchemes) {
            DynamicObjectCollection orgRows = otherScheme.getDynamicObjectCollection(ENTRY_ORG);
            for (DynamicObject row : orgRows) {
                DynamicObject org = row.getDynamicObject(FIELD_USE_ORG);
                Long occupiedId = org == null ? null : toLong(orgIdOf(org));
                if (occupiedId != null) {
                    occupiedIds.add(occupiedId);
                }
            }
        }
        return occupiedIds;
    }

    /**
     * 提示被其他方案引用的组织名称，多个组织以“、”分隔
     */
    private void showReferencedMessage(List<DynamicObject> orgs, Set<Long> occupiedIds) {
        List<String> names = new ArrayList<>();
        for (DynamicObject org : orgs) {
            Long orgId = toLong(orgIdOf(org));
            if (orgId != null && occupiedIds.contains(orgId)) {
                names.add(resolveOrgName(org));
            }
        }
        String template = ResManager.loadKDString("{0}被其他方案引用了", RES_ORG_REFERENCED, RES_MODULE);
        getView().showTipNotification(MessageFormat.format(template, String.join("、", names)));
    }

    /**
     * 读取使用组织字段的当前值，兼容多选（集合或数组）与单选（单个组织）两种取值形式
     */
    private List<DynamicObject> readSelectedOrgs() {
        List<DynamicObject> orgs = new ArrayList<>();
        if (orgFieldKey == null) {
            return orgs;
        }
        Object value = getModel().getValue(orgFieldKey);
        if (value instanceof Object[]) {
            for (Object item : (Object[]) value) {
                addOrg(orgs, item);
            }
        } else if (value instanceof Collection) {
            for (Object item : (Collection<?>) value) {
                addOrg(orgs, item);
            }
        } else {
            addOrg(orgs, value);
        }
        return orgs;
    }

    /**
     * 将取值项加入组织列表，忽略空值与重复组织。
     * 多选字段的选中项是包装对象（pkid 为 0），真正的组织基础资料挂在 fbasedataid 属性下，统一取出内层对象使用
     */
    private void addOrg(List<DynamicObject> orgs, Object item) {
        if (!(item instanceof DynamicObject)) {
            return;
        }
        DynamicObject org = unwrapMulBasedataItem((DynamicObject) item);
        Long orgId = toLong(orgIdOf(org));
        if (orgId == null) {
            return;
        }
        for (DynamicObject exist : orgs) {
            if (orgId.equals(toLong(orgIdOf(exist)))) {
                return;
            }
        }
        orgs.add(org);
    }

    /**
     * 当前使用组织字段值是否为多选取值形式（集合或数组）
     */
    private boolean isMultiValue() {
        if (orgFieldKey == null) {
            return true;
        }
        Object value = getModel().getValue(orgFieldKey);
        return value == null || value instanceof Collection || value.getClass().isArray();
    }

    /**
     * 多选基础资料字段按数组赋值时，元素须为内码（平台按内码加载基础资料），不能传基础资料对象
     */
    private Object[] toIdArray(List<DynamicObject> orgs) {
        Object[] ids = new Object[orgs.size()];
        for (int i = 0; i < orgs.size(); i++) {
            ids[i] = orgIdOf(orgs.get(i));
        }
        return ids;
    }

    /**
     * 多选基础资料的选中项为包装对象（属性 pkid / fbasedataid / fbasedataid_id 等），取出其内层的基础资料对象；
     * 不是包装对象时原样返回
     */
    private DynamicObject unwrapMulBasedataItem(DynamicObject item) {
        try {
            if (item.getDynamicObjectType().getProperty(FIELD_MUL_ITEM_BASEDATA) != null) {
                DynamicObject inner = item.getDynamicObject(FIELD_MUL_ITEM_BASEDATA);
                if (inner != null) {
                    return inner;
                }
            }
        } catch (Exception e) {
            logger.warn(String.format("解析多选组织项内层对象失败：%s", e.getMessage()));
        }
        return item;
    }

    /**
     * 读取多选组织项的内码：多选集合中的组织项 getPkValue 可能返回 0，此时改取 id 属性；
     * 两者都取不到时记录组织项的属性名便于排查
     */
    private Object orgIdOf(DynamicObject org) {
        if (org == null) {
            return null;
        }
        Object pk = org.getPkValue();
        if (pk instanceof Number && ((Number) pk).longValue() != 0L) {
            return pk;
        }
        Object id = null;
        try {
            id = org.get("id");
        } catch (Exception e) {
            id = null;
        }
        if ((id == null || (id instanceof Number && ((Number) id).longValue() == 0L)) && logger.isInfoEnabled()) {
            StringBuilder names = new StringBuilder();
            for (IDataEntityProperty property : org.getDynamicObjectType().getProperties()) {
                names.append(property.getName()).append('=').append(org.get(property.getName())).append("; ");
            }
            logger.info(String.format("多选组织项取不到内码：pk=%s，id=%s，属性：%s", pk, id, names));
        }
        return id == null ? pk : id;
    }

    /**
    /**
     * 收集组织列表的内码集合
     */
    private Set<Long> collectOrgIds(List<DynamicObject> orgs) {
        Set<Long> orgIds = new LinkedHashSet<>();
        for (DynamicObject org : orgs) {
            Long orgId = toLong(orgIdOf(org));
            if (orgId != null) {
                orgIds.add(orgId);
            }
        }
        return orgIds;
    }

    /**
     * 获取组织名称，名称为空时以内码兜底
     */
    private String resolveOrgName(DynamicObject org) {
        String name = org.getString(FIELD_ORG_NAME);
        if (name == null || name.trim().isEmpty()) {
            name = String.valueOf(orgIdOf(org));
        }
        return name;
    }

    /**
     * 解析使用组织字段的实际标识：按候选标识依次查找表单上的控件，找不到时返回 null
     */
    private void resolveOrgFieldKey() {
        if (orgFieldKey != null) {
            return;
        }
        for (String key : USE_ORG_FIELD_KEYS) {
            // 多选基础资料字段通过 getControl 取不到控件对象，以数据模型属性判断字段是否存在
            if (getControl(key) != null || getModel().getDataEntityType().getProperty(key) != null) {
                orgFieldKey = key;
                return;
            }
        }
        logger.warn("分配组织表单上未找到使用组织字段，无法回显与校验使用组织");
    }

    /**
     * 懒解析方案内码：实例字段在后续请求中为空时，从打开参数重新读取
     */
    private void resolveSchemeIdLazy() {
        if (schemeId == null) {
            schemeId = resolveSchemeId();
        }
    }

    /**
     * 解析当前方案内码：优先读取打开参数，其次读取页面缓存；取不到时返回 null
     */
    private Long resolveSchemeId() {
        Map<String, Object> customParams = getView().getFormShowParameter().getCustomParams();
        for (String key : SCHEME_ID_PARAM_KEYS) {
            if (customParams != null && customParams.containsKey(key)) {
                Long id = toLong(customParams.get(key));
                if (id != null) {
                    return id;
                }
            }
            String cached = getPageCache().get(key);
            if (cached != null && !cached.trim().isEmpty()) {
                Long id = toLong(cached);
                if (id != null) {
                    return id;
                }
            }
        }
        return null;
    }

    /**
     * 将取值转换为 Long：支持数字、数字字符串与 DynamicObject（取其内码）；无法转换时返回 null
     */
    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof DynamicObject) {
            return toLong(((DynamicObject) value).getPkValue());
        }
        if (value instanceof CharSequence) {
            try {
                return Long.valueOf(value.toString().trim());
            } catch (NumberFormatException e) {
                logger.warn(String.format("方案内码参数“%s”不是有效的数字", value));
                return null;
            }
        }
        return null;
    }

    /**
     * 判断按钮标识是否命中候选标识（忽略大小写）
     */
    private boolean containsKey(String[] keys, String itemKey) {
        for (String key : keys) {
            if (key.equalsIgnoreCase(itemKey)) {
                return true;
            }
        }
        return false;
    }
}

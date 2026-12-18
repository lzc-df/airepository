package kdec.ierp8.showcloud.showapp.common;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.servicehelper.user.UserServiceHelper;

/**
 * 车间（部门）负责人判定工具类（集中封装）
 * <p>
 * 判定口径：用户任职经历（bos_user.entryentity）中“负责人”勾选的行所对应的部门，由平台
 * {@link UserServiceHelper#getInchargeOrgs(long, boolean)} 统一取数，不包含下级组织。
 * 人员申请单列表行权限、审核操作、开始消毒操作统一调用本类，不得在各插件中重复实现。
 * </p>
 */
public final class XdOrgChargeHelper {

    private static final Log logger = LogFactory.getLog(XdOrgChargeHelper.class);

    private XdOrgChargeHelper() {
    }

    /**
     * 判断用户是否为目标组织的负责人
     * <p>
     * 用户内码或组织内码无效时直接返回 false。
     * </p>
     *
     * @param userId 用户内码
     * @param orgId  组织内码（申请进入车间或部门）
     * @return 是该组织负责人时返回 true
     */
    public static boolean isInCharge(long userId, long orgId) {
        if (userId <= 0L || orgId <= 0L) {
            return false;
        }
        for (Long chargeOrgId : getChargeOrgIds(userId)) {
            if (chargeOrgId != null && chargeOrgId.longValue() == orgId) {
                return true;
            }
        }
        return false;
    }

    /**
     * 查询用户作为负责人负责的组织内码列表
     *
     * @param userId 用户内码
     * @return 负责的组织内码列表（不可变），无负责组织时为空列表
     */
    public static List<Long> getChargeOrgIds(long userId) {
        if (userId <= 0L) {
            return Collections.emptyList();
        }
        List<Long> inchargeOrgIds = UserServiceHelper.getInchargeOrgs(userId, false);
        if (inchargeOrgIds == null || inchargeOrgIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> chargeOrgIds = new ArrayList<>(inchargeOrgIds.size());
        for (Long orgId : inchargeOrgIds) {
            if (orgId != null && orgId.longValue() > 0L) {
                chargeOrgIds.add(orgId);
            }
        }
        logger.info(String.format("用户[%s]负责的组织内码：%s", userId, chargeOrgIds));
        return Collections.unmodifiableList(chargeOrgIds);
    }
}

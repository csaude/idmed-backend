package mz.org.fgh.sifmoz.backend.protection

import grails.artefact.DomainClass
import grails.converters.JSON
import grails.core.GrailsApplication
import grails.plugin.springsecurity.SpringSecurityService
import grails.rest.RestfulController
import grails.validation.ValidationException
import mz.org.fgh.sifmoz.backend.base.BaseEntity
import mz.org.fgh.sifmoz.backend.stocklevel.StockLevel
import mz.org.fgh.sifmoz.backend.utilities.JSONSerializer
import org.apache.commons.lang.StringUtils
import org.apache.commons.text.CaseUtils
import org.pac4j.core.context.HttpConstants
import org.springframework.http.HttpMethod
import org.springframework.transaction.support.TransactionSynchronizationAdapter
import org.springframework.transaction.support.TransactionSynchronizationManager

import static org.springframework.http.HttpStatus.CREATED
import static org.springframework.http.HttpStatus.NOT_FOUND
import static org.springframework.http.HttpStatus.NO_CONTENT
import static org.springframework.http.HttpStatus.OK
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY

import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional

@ReadOnly
class RoleController extends RestfulController {

    RoleService roleService

    RequestmapService requestmapService

    GrailsApplication grailsApplication
    SpringSecurityService springSecurityService

    def sectionMap = [
            "Prescription": ["PatientVisit", "Pack", "Prescription","PrescriptionDetail" , "PatientVisitDetails","PrescribedDrug","PackagedDrug","PackagedDrugStock" ],
            "Pack": ["PatientVisit", "Pack", "Prescription","PrescriptionDetail" , "PatientVisitDetails","PrescribedDrug","PackagedDrug","PackagedDrugStock" ],
            "PharmaceuticalAttention": ["Tbscreening", "VitalSignsScreening", "AdherenceScreening","RamScreenings" , "PregnancyScreenings","PatientVisit"],
            "Patient": ["Patient", "PostoAdministrativo","Localidade"],
            "Episode": ["Episode","PatientTransReference"],
            "PatientServiceIdentifier": ["PatientServiceIdentifier"],
            "Stock": ["Stock","StockEntrance","StockAdjustment","StockCenter"],
            "Inventory": ["Stock","StockEntrance","StockAdjustment","StockCenter", "Inventory","InventoryStockAdjustment"],
            "Distribution": ["Stock", "StockEntrance", "StockAdjustment", "StockCenter", "Inventory", "StockDistributor", "StockDistributorBatch","StockLevel"],
    ]

    def sectionMethodActions = [
            "Prescription": [
                    (HttpMethod.POST): ["add", "remove"]
            ],
            "Pack": [
                    (HttpMethod.POST): ["add", "remove"]
            ],
            "PharmaceuticalAttention": [
                    (HttpMethod.POST): ["add"],
                    (HttpMethod.DELETE): ["remove"]
            ],
            "Patient": [
                    (HttpMethod.POST): ["add"],
                    (HttpMethod.PUT): ["edit"],
                    (HttpMethod.PATCH): ["edit"]
            ],
            "Episode": [
                    (HttpMethod.POST): ["add"],
                    (HttpMethod.PUT): ["edit"],
                    (HttpMethod.PATCH): ["edit", "remove"]
            ],
            "PatientServiceIdentifier": [
                    (HttpMethod.POST): ["add"],
                    (HttpMethod.PUT): ["edit"],
                    (HttpMethod.PATCH): ["edit"]
            ],
            "Stock": [
                    (HttpMethod.POST): ["add"],
                    (HttpMethod.PUT): ["edit"],
                    (HttpMethod.PATCH): ["edit"],

            ],
            "Inventory": [
                    (HttpMethod.POST): ["add", "open"],
                    (HttpMethod.PUT): ["edit"],
                    (HttpMethod.PATCH): ["edit"]
            ],
            "Distribution": [
                    (HttpMethod.POST): ["add", "open"],
                    (HttpMethod.PUT): ["edit"],
                    (HttpMethod.PATCH): ["edit"]
            ]
    ]

    def excludedSimpleNames = [
            "clinic", "province", "district", "menu", "drug",
            "therapeuticRegimen", "identifierType"
    ].collect { it.toLowerCase() }


    static final List<HttpMethod> HTTP_METHODS = [HttpMethod.POST, HttpMethod.PUT, HttpMethod.GET, HttpMethod.DELETE,
                                                  HttpMethod.PATCH]
    static responseFormats = ['json', 'xml']
    static allowedMethods = [save: "POST", update: "PUT", delete: "DELETE"]

    public static final String stockMenuCode = "03";
    public static final String dashboardMenuCode = "04";
    public static final String homeMenuCode = "08";
    public static final String ADMIN_AUTHORITY = "ROLE_ADMIN";

    RoleController() {
        super(Role)
    }

    def index(Integer max) {
        params.max = Math.min(max ?: 10, 100)
        render JSONSerializer.setObjectListJsonResponse(roleService.list(params)) as JSON
    }

    def show(Long id) {
        render JSONSerializer.setJsonObjectResponse(roleService.get(id)) as JSON
    }

    @Transactional
    def save(Role role) {
        if (role == null) {
            render status: NOT_FOUND
            return
        }
        if (role.hasErrors()) {
            transactionStatus.setRollbackOnly()
            respond role.errors
            return
        }

        try {

            if (role.menus == null) role.menus = new HashSet<>()
            if (role.uiSections == null) role.uiSections = new HashSet<>()
            Menu mandatoryMenu = Menu.findByCode(homeMenuCode)
            if (mandatoryMenu) role.menus.add(mandatoryMenu)
            if (role.active == true) {
                grantRequestMaps(role, loadDomainMenus())
            }
            roleService.save(role)

        } catch (ValidationException e) {
            respond role.errors
            return
        }
        clearRequestmapCacheAfterCommit()
        respond role, [status: CREATED, view: "show"]
    }

    @Transactional
    def update() {
        def objectJSON = request.JSON
        if (!objectJSON?.id) {
            render status: NOT_FOUND
            return
        }
        Role role = Role.get(objectJSON.id as String)
        if (role == null) {
            render status: NOT_FOUND
            return
        }

        // Load menus and sections from the DB by id. Do not data-bind the JSON into a Role:
        // binding would copy the nested JSON fields onto persistent Menu/UiSection objects
        // and link them to a transient Role.
        Set<Menu> newMenus = loadByIds(Menu, objectJSON.menus)
        Menu mandatoryMenu = Menu.findByCode(homeMenuCode)
        if (mandatoryMenu) newMenus.add(mandatoryMenu)
        Set<UiSection> newUiSections = loadByIds(UiSection, objectJSON.uiSections)

        Set<Menu> removedMenus = new HashSet<>(role.menus ?: [])
        removedMenus.removeAll(newMenus)
        Set<UiSection> removedUiSections = new HashSet<>(role.uiSections ?: [])
        removedUiSections.removeAll(newUiSections)

        role.name = objectJSON.name ?: role.name
        role.description = objectJSON.description ?: role.description
        if (objectJSON.containsKey('active') && objectJSON.active != null) role.active = objectJSON.active as boolean
        // authority is not changed here: the requestmaps hold it as text

        if (role.menus == null) role.menus = new HashSet<>()
        role.menus.clear()
        role.menus.addAll(newMenus)
        if (role.uiSections == null) role.uiSections = new HashSet<>()
        role.uiSections.clear()
        role.uiSections.addAll(newUiSections)

        if (!role.validate()) {
            transactionStatus.setRollbackOnly()
            respond role.errors
            return
        }

        try {
            Map<String, List<Menu>> domainMenus = loadDomainMenus()

            // 1. take away what was removed
            for (Menu menu : removedMenus) {
                processMenuRemoval(role, menu, domainMenus)
            }
            for (UiSection uiSection : removedUiSections) {
                removeUiSectionRequestMaps(role, uiSection)
            }
            // 2. grant everything the role has now (idempotent); this also puts back
            //    permissions shared with a section or menu that was removed
            if (role.active) {
                grantRequestMaps(role, domainMenus)
            }

            roleService.save(role)
        } catch (ValidationException e) {
            transactionStatus.setRollbackOnly()
            respond role.errors
            return
        }
        clearRequestmapCacheAfterCommit()
        render JSONSerializer.setJsonObjectResponse(role) as JSON
    }

    @Transactional
    def delete(Long id) {
        if (id == null || roleService.delete(id) == null) {
            render status: NOT_FOUND
            return
        }

        render status: NO_CONTENT
    }





    private static <T> Set<T> loadByIds(Class<T> clazz, def jsonList) {
        Set<T> result = new HashSet<>()
        jsonList?.each { item ->
            def id = (item instanceof Map) ? item.id : item
            if (id) {
                def entity = clazz.get(id as String)
                if (entity) result.add(entity)
            }
        }
        return result
    }

    /**
     * simpleName -> menus of each domain class that takes part in role permissions.
     * Built once per request (hasMenus() runs a query per class).
     */
    private Map<String, List<Menu>> loadDomainMenus() {
        Map<String, List<Menu>> result = [:]
        for (Class clazz : grailsApplication.getArtefacts("Domain")*.clazz) {
            try {
                if (java.lang.reflect.Modifier.isAbstract(clazz.getModifiers())) continue
                if (BaseEntity.isAssignableFrom(clazz) ||
                        clazz.simpleName in ['Role', 'SecUser', 'Requestmap']) {
                    result[clazz.simpleName] = clazz.newInstance().hasMenus() ?: []
                }
            } catch (Exception e) {
                log.error("Error reading menus of domain class ${clazz.name}: ${e.message}", e)
            }
        }
        return result
    }

    private static boolean isSecurityClass(String simpleName) {
        return simpleName in ['Role', 'SecUser', 'Requestmap']
    }

    /**
     * Grant the role every requestmap its current menus and UI sections give it.
     * Same rules as save(): for each menu, each of its domain classes is processed
     * with each of the role's UI sections.
     */
    private void grantRequestMaps(Role role, Map<String, List<Menu>> domainMenus) {
        Collection<UiSection> sections = role.uiSections ?: []
        for (Menu menu : role.menus) {
            domainMenus.each { String simpleName, List<Menu> menus ->
                if (!menus.contains(menu)) return
                if (isSecurityClass(simpleName)) {
                    saveRequestMaps(role, simpleName, null)
                } else {
                    sections.each { section -> saveRequestMaps(role, simpleName, section) }
                }
            }
            if (menu.code == stockMenuCode || menu.code == dashboardMenuCode) {
                ['dashBoard', 'drugStockFile'].each { saveRequestMaps(role, it, null) }
            }
        }
        for (UiSection uiSection : sections) {
            saveRequestMapsUiSection(role, uiSection)
        }
    }

    private void processMenuRemoval(Role role, Menu menu, Map<String, List<Menu>> domainMenus) {
        domainMenus.each { String simpleName, List<Menu> menus ->
            if (menus.contains(menu)) {
                removeRequestMapsForDomainClass(role, simpleName)
            }
        }
        // Handle special cases for stock and dashboard menus
        if (menu.code == stockMenuCode || menu.code == dashboardMenuCode) {
            ['dashBoard', 'drugStockFile'].each { removeRequestMapsForDomainClass(role, it) }
        }
    }

    /** Clear the requestmap cache once the new requestmaps are committed. */
    private void clearRequestmapCacheAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronizationAdapter() {
                @Override
                void afterCommit() {
                    springSecurityService.clearCachedRequestmaps()
                }
            })
        } else {
            springSecurityService.clearCachedRequestmaps()
        }
    }

/**
 * Remove the role from requestmaps for a specific domain class
 */
    private void removeRequestMapsForDomainClass(Role role, String simpleName) {
        def apiUrlPattern = '%/api/' + simpleName + '/**%'

        // Process each HTTP method
        for (HttpMethod method : HTTP_METHODS) {
            Requestmap requestMap = Requestmap.findByUrlIlikeAndHttpMethod(apiUrlPattern, method)
            if (requestMap) {
                removeRoleFromRequestMap(requestMap, role)
            }
        }
    }

/**
 * Remove the role from a requestmap's config attribute
 */
    private void removeRoleFromRequestMap(Requestmap requestMap, Role role) {
        List<String> authorities = requestMap.configAttribute.split(',').collect { it.trim() }
        if (!authorities.removeAll { it == role.authority }) {
            return
        }
        if (authorities.isEmpty()) {
            // never delete the requestmap: with rejectIfNoRule nobody could reach the URL anymore
            authorities.add(ADMIN_AUTHORITY)
        }
        requestMap.configAttribute = authorities.join(',')
        requestmapService.save(requestMap)
    }

/**
 * Remove requestmaps related to a UI section for a role. Permissions still given by
 * another section are put back by grantRequestMaps() afterwards.
 */
    private void removeUiSectionRequestMaps(Role role, UiSection uiSection) {
        Requestmap requestMap = Requestmap.findByUrlIlike(uiSection.requestMapUrl)
        if (requestMap) {
            removeRoleFromRequestMap(requestMap, role)
        }

        if (sectionMap.containsKey(uiSection.category)) {
            sectionMap[uiSection.category].each { simpleName ->
                for (HttpMethod method : HTTP_METHODS) {
                    if (method != HttpMethod.GET && isSectionMethodActionValid(uiSection.category, method, uiSection.action)) {
                        def apiUrlPattern = '%/api/' + simpleName + '/**%'
                        Requestmap apiRequestMap = Requestmap.findByUrlIlikeAndHttpMethod(apiUrlPattern, method)
                        if (apiRequestMap) {
                            removeRoleFromRequestMap(apiRequestMap, role)
                        }
                    }
                }
            }
        }
    }

    private saveRequestMapsUiSection(Role role,UiSection uiSection) {
        Requestmap requestMap = Requestmap.findByUrlIlike(uiSection.requestMapUrl)
        if (requestMap) {
            String actualConfigAttribute = requestMap.configAttribute
            if (!hasAuthority(actualConfigAttribute, role.authority)) {
                String newConfigAttribute = role.authority + "," + actualConfigAttribute
                requestMap.setConfigAttribute(newConfigAttribute)
                requestmapService.save(requestMap)
            }
        }
    }

    private saveRequestMaps(Role role, String simpleName, UiSection uiSection) {
        // Skip processing for excluded simple names
        if (excludedSimpleNames.contains(simpleName.toLowerCase())) {
            return
        }

        def apiUrlPattern = '%/api/' + simpleName + '/**%'

        for (HttpMethod method : HTTP_METHODS) {
            // Handle GET method separately as it has different logic
            if (method == HttpMethod.GET) {
                updateRequestMapForMethod(apiUrlPattern, method, role)
                continue
            }
            if (method == HttpMethod.POST || method == HttpMethod.PATCH || method == HttpMethod.DELETE) {
                if (apiUrlPattern.contains('Report'))  {
                    updateRequestMapForMethod(apiUrlPattern, method, role)
                    continue
                }
            }

            // Skip if uiSection is not provided
            if (!uiSection) {
                continue
            }

            String sectionDescription = uiSection.category
            String action = uiSection.action

            // Check if this section supports this method and action
            if (isSectionMethodActionValid(sectionDescription, method, action)) {
                // Check if the simpleName is in the section's list
                if (isInSection(sectionDescription, simpleName)) {
                    updateRequestMapForMethod(apiUrlPattern, method, role)
                }
                /*
                if (simpleName == 'Inventory' && method == HttpMethod.POST && sectionDescription == 'Inventory'){
                    if (isInSection(sectionDescription, simpleName)) {
                        updateRequestMapForMethod(apiUrlPattern, method, role)
                    }
                }
                 */

            }
        }
    }


    private boolean isSectionMethodActionValid(String sectionDescription, HttpMethod method, String action) {
        def methodActions = sectionMethodActions[sectionDescription]
        return methodActions && methodActions[method] && methodActions[method].contains(action)
    }

// Helper method to check if a simpleName is in a section's list
    private boolean isInSection(String sectionDescription, String simpleName) {
       return sectionMap.containsKey(sectionDescription) &&
                sectionMap[sectionDescription].contains(simpleName)
    }

// Exact match on the comma separated authorities (avoids ROLE_X matching ROLE_X_Y)
    private static boolean hasAuthority(String configAttribute, String authority) {
        return configAttribute != null && configAttribute.split(',')*.trim().contains(authority)
    }

// Helper method to update the request map for a specific URL and HTTP method
    private void updateRequestMapForMethod(String urlPattern, HttpMethod method, Role role) {
        Requestmap requestMap = Requestmap.findByUrlIlikeAndHttpMethod(urlPattern, method)
        if (requestMap) {
            String currentAuthority = requestMap.configAttribute
            if (!hasAuthority(currentAuthority, role.authority)) {
                String newAuthority = role.authority + "," + currentAuthority
                requestMap.setConfigAttribute(newAuthority)
                requestmapService.save(requestMap)
            }
        }
    }





}

package com.dat.erp.services;

import com.dat.erp.dto.request.CreateEmployeeRequest;
import com.dat.erp.dto.request.EmployeeListRequest;
import com.dat.erp.dto.response.EmployeeResponse;
import com.dat.erp.dto.response.PaginationResponse;
import com.dat.erp.dto.response.employee.EmployeeListItem;
import com.dat.erp.entities.Role;
import com.dat.erp.entities.UserProfile;

public interface EmployeeAccountService {
    EmployeeResponse createEmployee(CreateEmployeeRequest request);

    /** Internal scoped provisioning only; never exposed through the HR public controller. */
    UserProfile createStoreDriver(CreateEmployeeRequest request, String companyCode, Role role, String password);

    UserProfile createStoreDriver(CreateEmployeeRequest request, String companyCode, Role role, String password, String username);

    PaginationResponse<EmployeeListItem> getEmployees(EmployeeListRequest request);
}


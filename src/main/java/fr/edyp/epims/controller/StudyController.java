/*
 * Copyright (C) 2021
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the CeCILL FREE SOFTWARE LICENSE AGREEMENT
 * ; either version 2.1
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * CeCILL License V2.1 for more details.
 *
 * You should have received a copy of the CeCILL License
 * along with this program; If not, see <http://www.cecill.info/licences/Licence_CeCILL_V2.1-en.html>.
 */

package fr.edyp.epims.controller;

import fr.edyp.epims.database.dao.*;
import fr.edyp.epims.database.entities.*;
import fr.edyp.epims.database.entitytojson.Converter;
import fr.edyp.epims.json.Category;
import fr.edyp.epims.json.ProjectJson;
import fr.edyp.epims.json.StudyJson;
import fr.edyp.epims.path.PathManager;
import fr.edyp.epims.preferences.PreferencesKeys;
import fr.edyp.epims.preferences.ServerEpimsPreferences;

import fr.edyp.epims.util.error.EpimServerException;
import fr.edyp.epims.util.error.EpimsErrorCode;
import fr.edyp.epims.version.DatabaseVersionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.util.*;
import java.util.prefs.Preferences;


/**
 * Controller that handles API operations for managing studies within the system.
 * Provides endpoints for creating studies, changing study status and comments,
 * and adding members to a study.
 */
// Use Global Exception Handler. See GlobalExceptionHandler
@RestController
@RequestMapping("/api")
public class StudyController {

    private static final Logger LOGGER = LoggerFactory.getLogger(StudyController.class);

    @Autowired
    StudyRepository studyRepository;

    @Autowired
    ProjectRepository projectRepository;

    @Autowired
    ActorRepository actorRepository;

    @Autowired
    ContactRepository contactRepository;

    @Autowired
    StudyContactsRepository studyContactsRepository;

    @Autowired
    ArchiveService archiveService;

    @Autowired
    private Environment env;

    @Autowired
    PathManager pathManager;

    @Autowired
    SampleRepository sampleRepository;

    @Transactional
    @PostMapping("/addstudy")
    public ResponseEntity<StudyJson> addStudy(@RequestBody StudyJson studyJson) {

        int projectId = studyJson.getProjectId();
        Project project = null;
        if (projectId != -1) {
            Optional<Project> projectOpt = projectRepository.findById(projectId);
            if (projectOpt.isEmpty()) {
                throw new EpimServerException(EpimsErrorCode.PROJECT_NOT_FOUND, "Project ID: " + projectId);
            }

            project = projectOpt.get();
        }


        Optional<Actor> actorOpt = actorRepository.findById(studyJson.getActorKey());
        if (actorOpt.isEmpty()) {
            throw new EpimServerException(EpimsErrorCode.ACTOR_NOT_FOUND, "Actor Key: " + studyJson.getActorKey());
        }
        Actor actor = actorOpt.get();

        Set<Actor> actors = new HashSet<>();
        for (String actorKey : studyJson.getActorsKey()) {
            actorOpt = actorRepository.findById(actorKey);
            if (actorOpt.isEmpty()) {
                throw new EpimServerException(EpimsErrorCode.ACTOR_NOT_FOUND, "Actor Key: " + actorKey);
            }
            actors.add(actorOpt.get());
        }

        Optional<Study> existingStudyByNomenclature = studyRepository.findByNomenclatureTitle(studyJson.getNomenclatureTitle());
        if (existingStudyByNomenclature.isPresent()) {
            throw new EpimServerException(EpimsErrorCode.DUPLICATE_NOMENCLATURE,
                    "A study with nomenclature title '" + studyJson.getNomenclatureTitle() + "' already exists");
        }

        Optional<Study> existingStudyByTitle = studyRepository.findByTitle(studyJson.getTitle());
        if (existingStudyByTitle.isPresent()) {
            throw new EpimServerException(EpimsErrorCode.DUPLICATE_TITLE,
                    "A study with title '" + studyJson.getTitle() + "' already exists");
        }


        Set<StudyContacts> studyContactsSet = new HashSet<>();

        Study study = new Study(
            actor, project, studyJson.getTitle(), studyJson.getNomenclatureTitle(),
            studyJson.getLongTitle(), studyJson.getDescription(), studyJson.getIdentificationType(),
            studyJson.getContractualFrame(), Boolean.FALSE, studyJson.getCreationDate(), null,
           null,  studyJson.getStatus(), studyJson.getConfidential(), actors, studyContactsSet, null, null, studyJson.getComment()
        );
        study.setCategory(studyJson.getCategory());

        study = studyRepository.save(study);

        // Create the BLANK sample for the study
        String blankSampleName = study.getNomenclatureTitle() + "_BLANK";
        Sample blankSample = new Sample(blankSampleName, study, Sample.AVAILABLE_STATUS_VALUE);
        blankSample.setCategory(Category.BLANK);
        blankSample.setCreationDate(new Date());
        blankSample.setActor(actor);
        sampleRepository.save(blankSample);

        for (Integer contactKey : studyJson.getContactsKey()) {
            Optional<Contact> contactOpt = contactRepository.findById(contactKey);
            if (contactOpt.isEmpty()) {
                throw new EpimServerException(EpimsErrorCode.CONTACT_NOT_FOUND, "Contact Key: " + contactKey);
            }
            Contact contact = contactOpt.get();
            StudyContacts studyContact = new StudyContacts(contact, study);
            studyContact = studyContactsRepository.save(studyContact);
            studyContactsSet.add(studyContact);
        }

        study.setStudyContactses(studyContactsSet);

        // Create the Study Directory in the correct Program/Project Directory (or in _UNCLASS_ directories when no program or project is specified)
        Preferences preferences = ServerEpimsPreferences.root();
        String epimsRepository = preferences.get(PreferencesKeys.PIMS_ROOT, env.getProperty("epims.repository"));
        File parentDir = new File(epimsRepository);
        boolean studyDirCreated = false;
        if (parentDir.exists() && parentDir.isDirectory()) {
            File[] files = parentDir.listFiles();


            Program p = (project != null) ? project.getProgram() : null;
            String programDirName = null;
            if (p == null) {
                programDirName = "_UNCLASS_";
            } else {
                programDirName = p.getNomenclatureTitle();
            }

            String projectDirName = null;
            if (project == null) {
                projectDirName = "_UNCLASS_";
            } else {
                projectDirName = project.getNomenclatureTitle();
            }

            // look for correct Program and Project Directory and Create Study Directory and its sub-directories
            if(files != null ) {
                for (File f : files) {
                    if (f.isDirectory()) {
                        String name = f.getName();
                        if (name.length() == 1) {
                            char c = name.charAt(0);
                            if ((c >= 'a') && (c <= 'z')) {
                                File[] azFiles = f.listFiles();
                                if (azFiles != null) {
                                    for (File azf : azFiles) {
                                        if (azf.getName().equals(programDirName)) {
                                            File projectDir = new File(azf.getAbsolutePath() + "/" + projectDirName);
                                            if (projectDir.exists()) {
                                                File studyDir = new File(projectDir.getAbsolutePath() + "/" + study.getNomenclatureTitle());
                                                studyDir.mkdir();
                                                studyDirCreated = true;
                                                File dataDir = new File(studyDir.getAbsolutePath() + "/data");
                                                dataDir.mkdir();
                                                File samplesDir = new File(studyDir.getAbsolutePath() + "/samples");
                                                samplesDir.mkdir();
                                                File samplesDataDir = new File(samplesDir.getAbsolutePath() + "/data");
                                                samplesDataDir.mkdir();
                                                File rawDir = new File(samplesDataDir.getAbsolutePath() + "/RAW");
                                                rawDir.mkdir();
                                                break;
                                            }
                                        }
                                    }
                                }
                                if (studyDirCreated) {
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!studyDirCreated) {
            throw new EpimServerException(EpimsErrorCode.STUDY_DIRECTORY_ACCESS_ERROR, "Study Key: " + study.getNomenclatureTitle());
        }

        DatabaseVersionManager.getSingleton().bumpVersion(StudyJson.class, null);
        DatabaseVersionManager.getSingleton().bumpVersion(ProjectJson.class, null);

        return new ResponseEntity<>(Converter.convert(study), HttpStatus.OK);

    }

    @Transactional
    @PostMapping("/studychangestatus/{studyId}")
    public ResponseEntity<StudyJson> studyChangeStatus(@RequestBody String status, @PathVariable("studyId") int studyId) {

        Optional<Study> s = studyRepository.findById(studyId);
        if (s.isEmpty()) {
            throw new EpimServerException(EpimsErrorCode.STUDY_NOT_FOUND, "Study Key: " + studyId);
        }

        Study study = s.get();
        study.setStatus(status);

        Study studySaved = studyRepository.save(s.get());

        DatabaseVersionManager.getSingleton().bumpVersion(StudyJson.class, null);

        return new ResponseEntity<>(Converter.convert(studySaved), HttpStatus.OK);
    }

    @Transactional
    @PostMapping("/studychangecomment/{studyId}")
    public ResponseEntity<StudyJson> studyChangeComment(@RequestBody String comment, @PathVariable("studyId") int studyId) {

        Optional<Study> s = studyRepository.findById(studyId);
        if (s.isEmpty()) {
            throw new EpimServerException(EpimsErrorCode.STUDY_NOT_FOUND, "Study Key: " + studyId);
        }

        Study study = s.get();
        study.setComment(comment);

        Study studySaved = studyRepository.save(s.get());

        DatabaseVersionManager.getSingleton().bumpVersion(StudyJson.class, null);

        return new ResponseEntity<>(Converter.convert(studySaved), HttpStatus.OK);
    }

    @Transactional
    @PostMapping("/studyaddmember/{studyId}")
    public ResponseEntity<StudyJson> addMember(@RequestBody List<String> actorIds, @PathVariable("studyId") int studyId) {

        Optional<Study> s = studyRepository.findById(studyId);
        if (s.isEmpty()) {
            throw new EpimServerException(EpimsErrorCode.STUDY_NOT_FOUND, "Study Key: " + studyId);
        }


        for (String actorId : actorIds) {

            Optional<Actor> a = actorRepository.findById(actorId);
            if (a.isEmpty()) {
                throw new EpimServerException(EpimsErrorCode.ACTOR_NOT_FOUND, "Actor Key: " + actorId);
            }

            s.get().addMember(a.get());
        }

        Study studySaved = studyRepository.save(s.get());

        DatabaseVersionManager.getSingleton().bumpVersion(StudyJson.class, null);

        return new ResponseEntity<>(Converter.convert(studySaved), HttpStatus.OK);
    }


    @Transactional
    @PostMapping("/studyaddcontact/{studyId}")
    public ResponseEntity<StudyJson> addContact(@RequestBody List<Integer> contactIds, @PathVariable("studyId") int studyId) {

        Optional<Study> s = studyRepository.findById(studyId);
        if (s.isEmpty()) {
            throw new EpimServerException(EpimsErrorCode.STUDY_NOT_FOUND, "Study Key: " + studyId);
        }

        Set<StudyContacts> studyContactsSet = null;

        StudyContacts studyContact = null;
        for (Integer contactId : contactIds) {

            Optional<Contact> c = contactRepository.findById(contactId);
            if (c.isEmpty()) {
                throw new EpimServerException(EpimsErrorCode.CONTACT_NOT_FOUND, "Contact Key: " + contactId);
            }

            studyContact = new StudyContacts(c.get(), s.get());
            studyContact = studyContactsRepository.save(studyContact);

            if (studyContactsSet == null) {
                Study study = studyContact.getStudy();
                studyContactsSet = study.getStudyContactses();
                if (studyContactsSet == null) {
                    studyContactsSet = new HashSet<>();
                }
            }

            studyContactsSet.add(studyContact);
        }

        Study study = studyContact.getStudy();
        study.setStudyContactses(studyContactsSet);

        DatabaseVersionManager.getSingleton().bumpVersion(StudyJson.class, null);

        return new ResponseEntity<>(Converter.convert(study), HttpStatus.OK);

    }


    //@Transactional(readOnly = true)
    @GetMapping("/studies")
    public ResponseEntity<List<StudyJson>> getAllStudies() {
        List<Study> studies = new ArrayList<>(studyRepository.findAll());

        if (studies.isEmpty()) {
            return new ResponseEntity<>(HttpStatus.NO_CONTENT);
        }

        ArrayList<StudyJson> studyJsonList = new ArrayList<>();
        for (Study study : studies) {
            StudyJson studyJson = Converter.convert(study);
            studyJsonList.add(studyJson);
        }
        Collections.sort(studyJsonList);

       return ControllerUtil.createResponseWithVersion(studyJsonList, StudyJson.class);
    }

    @Transactional(readOnly = true)
    @GetMapping("/study/{studyId}")
    public ResponseEntity<StudyJson> getStudy( @PathVariable("studyId") int studyId) {
        Optional<Study> stdOp = studyRepository.findById(studyId);
        if (stdOp.isEmpty()) {
            throw new EpimServerException(EpimsErrorCode.STUDY_NOT_FOUND, "Study Key: " + studyId);
        }

        StudyJson studyJson = Converter.convert(stdOp.get());

        return new ResponseEntity<StudyJson>(studyJson, HttpStatus.OK);
    }

}


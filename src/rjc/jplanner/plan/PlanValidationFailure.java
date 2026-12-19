/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan;

/*************************************************************************************************/
/********************** Plan validation failures with user-facing messages **********************/
/*************************************************************************************************/

public interface PlanValidationFailure
{
  // a check rejected a scheduling input
  final class InvalidInput extends IllegalArgumentException implements PlanValidationFailure
  {
    private static final long serialVersionUID = 1L; // exception serialization version

    /***************************************** constructor *****************************************/
    public InvalidInput( String message )
    {
      // retain the specific input validation reason
      super( message );
    }

    /***************************************** constructor *****************************************/
    public InvalidInput( String message, Throwable cause )
    {
      // add task context without losing the original validation failure
      super( message, cause );
    }
  }

  // a check rejected the plan's outline or dependency structure
  final class InvalidStructure extends IllegalStateException implements PlanValidationFailure
  {
    private static final long serialVersionUID = 1L; // exception serialization version

    /***************************************** constructor *****************************************/
    public InvalidStructure( String message )
    {
      // retain the specific structural validation reason
      super( message );
    }
  }
}
